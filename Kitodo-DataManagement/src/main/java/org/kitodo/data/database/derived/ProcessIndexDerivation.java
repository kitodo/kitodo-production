/*
 * (c) Kitodo. Key to digital objects e. V. <contact@kitodo.org>
 *
 * This file is part of the Kitodo project.
 *
 * It is licensed under GNU General Public License version 3 or later.
 *
 * For the full copyright and license information, please read the
 * GPL3-License.txt file that was distributed with this source code.
 */

package org.kitodo.data.database.derived;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import jakarta.persistence.PersistenceException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hibernate.Session;
import org.hibernate.StatelessSession;
import org.kitodo.data.database.beans.Batch;
import org.kitodo.data.database.beans.Comment;
import org.kitodo.data.database.beans.DerivedProcessIndex;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Project;
import org.kitodo.data.database.beans.Ruleset;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.enums.DerivationType;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.HibernateUtil;

/**
 * Derives the data for the fulltext search of processes: the search
 * tokens of a process, from its database relations and its meta.xml file,
 * stored as one row of {@link DerivedProcessIndex} per process. The row also
 * has the modification time of meta.xml, so changes made to the file outside
 * of Kitodo are found by the background job.
 */
public class ProcessIndexDerivation implements Derivation<DerivedProcessIndex> {

    /**
     * Name of the derivation.
     */
    public static final String NAME = DerivationType.PROCESS_INDEX.getName();

    /**
     * Version of the derivation logic. To be increased when the logic changes
     * so that the stored tokens are no longer correct.
     */
    public static final int CURRENT_VERSION = 1;

    /**
     * Data of other entities read by {@link #loadSources(List)}. Keep both in
     * step: data read there but not declared here is only updated by the
     * scheduled checks.
     */
    private static final List<DerivationDependency> DEPENDENCIES = List.of(
        DerivationDependency.of(Project.class, "title",
                "SELECT x.id, p.id FROM Process p JOIN p.project x WHERE x.id IN (:ids)", false),
        DerivationDependency.of(Ruleset.class, "file",
                "SELECT x.id, p.id FROM Process p JOIN p.ruleset x WHERE x.id IN (:ids)", false),
        DerivationDependency.of(Batch.class, "title",
                "SELECT x.id, p.id FROM Batch x JOIN x.processes p WHERE x.id IN (:ids)", true),
        DerivationDependency.of(Task.class, "title",
                "SELECT x.id, x.process.id FROM Task x WHERE x.id IN (:ids) AND x.process IS NOT NULL", true),
        DerivationDependency.of(Comment.class, "message",
                "SELECT x.id, x.process.id FROM Comment x WHERE x.id IN (:ids) AND x.process IS NOT NULL", true));

    private static final Logger logger = LogManager.getLogger(ProcessIndexDerivation.class);

    private static final int DEFAULT_INGEST_THREADS = 4;
    private static final int DEFAULT_INGEST_TIMEOUT_SECONDS = 60;

    private final Function<ProcessTokenSource, DerivationResult<DerivedProcessIndex>> rowComputer;
    private volatile int ingestThreads = DEFAULT_INGEST_THREADS;
    private volatile int ingestTimeoutSeconds = DEFAULT_INGEST_TIMEOUT_SECONDS;

    /**
     * Creates the derivation of the fulltext search data of processes.
     */
    public ProcessIndexDerivation() {
        this.rowComputer = ProcessIndexDerivation::computeRow;
    }

    /**
     * Creates the derivation with another way to compute a row, for tests that
     * simulate slow or hanging files.
     */
    ProcessIndexDerivation(Function<ProcessTokenSource, DerivationResult<DerivedProcessIndex>> rowComputer) {
        this.rowComputer = rowComputer;
    }

    @Override
    public DerivationType getType() {
        return DerivationType.PROCESS_INDEX;
    }

    @Override
    public int getCurrentVersion() {
        return CURRENT_VERSION;
    }

    @Override
    public Class<?> getSourceClass() {
        return Process.class;
    }

    @Override
    public List<String> getOutputTableNames() {
        return List.of("derived_process_index");
    }

    /**
     * Returns the class of the rows. Every derived process has a row, so
     * fewer rows mean that rows were lost, for example because the table was
     * left out of a backup.
     */
    @Override
    public Class<?> getOutputClassWithRowPerSource() {
        return DerivedProcessIndex.class;
    }

    /**
     * Sets how many threads read the meta.xml files, and how many seconds to wait
     * for the next file to be read.
     */
    @Override
    public void setMetaXmlReadOptions(int threads, int timeoutSeconds) {
        this.ingestThreads = Math.max(1, threads);
        this.ingestTimeoutSeconds = Math.max(1, timeoutSeconds);
    }

    /**
     * Computes the rows. The data of the processes is read with four projection
     * queries in a short read-only session, then the tokens are built without
     * database access, by several threads in parallel, as reading the meta.xml
     * files from a network drive mostly means waiting. Errors such as an
     * unreadable meta.xml file make the row degraded; an unexpected error for one
     * process makes only its row failed.
     */
    @Override
    public List<DerivationResult<DerivedProcessIndex>> derive(List<Integer> processIds)
            throws DAOException, InterruptedException {
        return computeRows(new ArrayList<>(loadSources(processIds)));
    }

    /**
     * Computes the rows of the given processes in parallel, in their order. If
     * no row is finished for the configured time, the drive with the meta.xml
     * files is considered not responding: the rows not yet finished are
     * returned as failed, so that they keep their data and are derived again in
     * the next run, and the waiting threads are abandoned, as blocked file
     * access cannot be interrupted. If the calling thread is interrupted, no
     * rows are returned: the rows not finished yet have not failed.
     *
     * @throws InterruptedException
     *             if the calling thread is interrupted while waiting
     */
    List<DerivationResult<DerivedProcessIndex>> computeRows(List<ProcessTokenSource> sources) throws InterruptedException {
        if (sources.isEmpty()) {
            return List.of();
        }
        int timeoutSeconds = ingestTimeoutSeconds;
        ExecutorService executor = newDaemonThreadPool(Math.min(ingestThreads, sources.size()), "DerivedData-read");
        Map<Integer, DerivationResult<DerivedProcessIndex>> rows = new HashMap<>();
        try {
            CompletionService<DerivationResult<DerivedProcessIndex>> completion = new ExecutorCompletionService<>(executor);
            for (ProcessTokenSource source : sources) {
                completion.submit(() -> computeRowSafely(source));
            }
            while (rows.size() < sources.size()) {
                Future<DerivationResult<DerivedProcessIndex>> finished = completion.poll(timeoutSeconds, TimeUnit.SECONDS);
                if (Objects.isNull(finished)) {
                    logger.warn("No meta.xml file could be read for {} seconds, {} processes are derived again "
                            + "in the next run", timeoutSeconds, sources.size() - rows.size());
                    break;
                }
                DerivationResult<DerivedProcessIndex> row = getResult(finished);
                rows.put(row.getKey(), row);
            }
        } finally {
            executor.shutdownNow();
        }
        List<DerivationResult<DerivedProcessIndex>> result = new ArrayList<>(sources.size());
        for (ProcessTokenSource source : sources) {
            DerivationResult<DerivedProcessIndex> row = rows.get(source.id());
            result.add(Objects.nonNull(row) ? row
                    : DerivationResult.failed(source.id(),
                        "reading meta.xml did not finish within " + timeoutSeconds + " seconds"));
        }
        return result;
    }

    /**
     * Computes the row of a process; a runtime exception makes it a failed row.
     */
    private DerivationResult<DerivedProcessIndex> computeRowSafely(ProcessTokenSource source) {
        try {
            return rowComputer.apply(source);
        } catch (RuntimeException e) {
            return DerivationResult.failed(source.id(), DerivationResult.describeException(e));
        }
    }

    /**
     * Returns the row computed by a reader thread, rethrowing errors such as
     * {@link OutOfMemoryError}.
     */
    private static DerivationResult<DerivedProcessIndex> getResult(Future<DerivationResult<DerivedProcessIndex>> finished) throws InterruptedException {
        try {
            return finished.get();
        } catch (ExecutionException e) {
            // only errors get here, as runtime exceptions become failed rows
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(e.getCause());
        }
    }

    /**
     * Computes the row of a process from its data, meta.xml and ruleset.
     */
    private static DerivationResult<DerivedProcessIndex> computeRow(ProcessTokenSource source) {
        ProcessTokens tokens = ProcessTokens.of(source);
        return DerivationResult.of(source.id(), new DerivedProcessIndex(source.id(), tokens.getTokens(),
                tokens.getMetaXmlMtime()), tokens.getErrors(), tokens.getWarnings());
    }

    /**
     * Stores the rows. A row that has not changed is not written again, which
     * spares the fulltext index. A process whose derivation failed keeps its
     * row, so that it is still found with the tokens of its last successful
     * derivation. If it has none, it gets a row with only the token that all
     * rows have, so that it is found by searches that only exclude words.
     */
    @Override
    public void storeOutputs(List<DerivationResult<DerivedProcessIndex>> results, StatelessSession session) {
        for (DerivationResult<DerivedProcessIndex> result : results) {
            if (!result.isFailed()) {
                session.upsert(result.getOutput());
            } else if (Objects.isNull(session.get(DerivedProcessIndex.class, result.getKey()))) {
                session.insert(new DerivedProcessIndex(result.getKey(), ProcessTokens.ALL_ROWS, null));
            }
        }
    }

    @Override
    public void removeOutputs(Collection<Integer> processIds, StatelessSession session) {
        session.createMutationQuery("DELETE FROM DerivedProcessIndex WHERE id IN (:ids)").setParameter("ids", processIds)
                .executeUpdate();
    }

    /**
     * Returns the data of other entities that the search data of a process is
     * made of, see {@link #loadSources(List)}.
     */
    @Override
    public List<DerivationDependency> getDependencies() {
        return DEPENDENCIES;
    }

    /**
     * Finds the processes whose meta.xml file has another modification time
     * than when their row was derived, which means that the file was changed
     * without Kitodo. Only processes with complete data are checked, as the
     * others are derived again anyway. The times are compared for difference,
     * not for "newer", because restoring a backup can make a file older, and
     * some file systems store times only in steps of 2 seconds.
     */
    @Override
    public ExternalChangeCheck findSourcesWithChangedExternalData(int afterKey, int max, int threads,
            int timeoutSeconds) throws DAOException, InterruptedException {
        Map<Integer, Long> storedMtimes = getStoredMetaXmlMtimes(afterKey, max);
        if (storedMtimes.isEmpty()) {
            return null;
        }
        return findChangedProcessMetadatas(storedMtimes, ProcessIndexDerivation::readMetaXmlModificationTime, threads,
            timeoutSeconds);
    }

    /**
     * Reads the current modification time of the meta.xml file of a process.
     *
     * @return the modification time, or {@code null} if there is no file
     * @throws UncheckedIOException
     *             if it cannot be determined whether there is a file
     */
    private static Long readMetaXmlModificationTime(Integer processId) {
        try {
            return ProcessMetadata.getMetaXmlModificationTime(processId);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Returns the modification times of the meta.xml files that the rows of
     * the processes with complete data were derived from.
     *
     * @param afterKey
     *            only processes with an ID greater than this one are returned
     * @param max
     *            maximum number of processes
     * @return the modification times by process ID, in ascending order of the
     *         IDs; the time is {@code null} if there was no file
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public Map<Integer, Long> getStoredMetaXmlMtimes(int afterKey, int max) throws DAOException {
        Map<Integer, Long> storedMtimes = new LinkedHashMap<>();
        try (Session session = HibernateUtil.getSession()) {
            for (Object[] row : session.createQuery("SELECT d.id, d.metaXmlMtime FROM DerivedProcessIndex d "
                    + "WHERE d.id > :afterKey AND EXISTS (SELECT 1 FROM DerivationState s WHERE s.derivationType = "
                    + ":derivationType AND s.sourceId = d.id AND s.status = :ok) ORDER BY d.id",
                Object[].class).setParameter("afterKey", afterKey)
                    .setParameter("derivationType", getType().getId()).setParameter("ok", DerivationStatus.OK)
                    .setMaxResults(max).list()) {
                storedMtimes.put((Integer) row[0], (Long) row[1]);
            }
            return storedMtimes;
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Reads the current modification times of the meta.xml files of the given
     * processes with several threads in parallel, as on a network drive most
     * of the time is spent waiting for the server, and returns the processes
     * whose time differs from the stored one. Waits at most the given time,
     * for example because the drive does not respond: the processes not
     * checked by then are counted as skipped, and the waiting threads are
     * abandoned, as blocked file access cannot be interrupted. A process whose
     * file cannot be accessed is counted as skipped, too, and not as changed,
     * as nothing is known about its file.
     *
     * @param storedMtimes
     *            stored modification times by process ID, in ascending order
     *            of the IDs
     * @param mtimeReader
     *            reads the current modification time of the meta.xml file of
     *            a process, returns {@code null} if there is no file, and
     *            throws an {@link UncheckedIOException} if the file cannot be
     *            accessed
     * @param threads
     *            number of threads
     * @param timeoutSeconds
     *            time limit for all processes
     * @return the changed processes, and how many were skipped
     */
    static ExternalChangeCheck findChangedProcessMetadatas(Map<Integer, Long> storedMtimes,
            Function<Integer, Long> mtimeReader, int threads, int timeoutSeconds) throws InterruptedException {
        List<Map.Entry<Integer, Long>> rows = new ArrayList<>(storedMtimes.entrySet());
        int partSize = (rows.size() + threads - 1) / threads;
        ExecutorService executor = newDaemonThreadPool(Math.min(threads, rows.size()), "DerivedData-check");
        try {
            List<Future<ExternalChangeCheck>> parts = new ArrayList<>();
            for (int from = 0; from < rows.size(); from += partSize) {
                List<Map.Entry<Integer, Long>> part = rows.subList(from, Math.min(rows.size(), from + partSize));
                parts.add(executor.submit(() -> findChangedProcessMetadatasOfPart(part, mtimeReader)));
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            List<Integer> changed = new ArrayList<>();
            int skipped = 0;
            for (int i = 0; i < parts.size(); i++) {
                try {
                    ExternalChangeCheck part = parts.get(i).get(Math.max(0, deadline - System.nanoTime()),
                        TimeUnit.NANOSECONDS);
                    changed.addAll(part.changedKeys());
                    skipped += part.skipped();
                } catch (TimeoutException e) {
                    skipped += Math.min(partSize, rows.size() - i * partSize);
                } catch (ExecutionException e) {
                    throw new IllegalStateException(e.getCause());
                }
            }
            return new ExternalChangeCheck(changed, rows.size() - skipped, skipped, rows.get(rows.size() - 1).getKey());
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Compares the stored modification times of one part of the processes with
     * the current ones. Processes whose file cannot be accessed are skipped.
     */
    private static ExternalChangeCheck findChangedProcessMetadatasOfPart(List<Map.Entry<Integer, Long>> part,
            Function<Integer, Long> mtimeReader) {
        List<Integer> changed = new ArrayList<>();
        int skipped = 0;
        for (Map.Entry<Integer, Long> row : part) {
            try {
                if (!Objects.equals(row.getValue(), mtimeReader.apply(row.getKey()))) {
                    changed.add(row.getKey());
                }
            } catch (UncheckedIOException e) {
                logger.debug("Cannot check the meta.xml file of process {} for changes: {}", row.getKey(),
                    String.valueOf(e.getCause()));
                skipped++;
            }
        }
        return new ExternalChangeCheck(changed, part.size() - skipped, skipped, part.get(part.size() - 1).getKey());
    }

    /**
     * Creates a thread pool of daemon threads, so that threads blocked by a
     * drive that does not respond do not keep the application from stopping.
     */
    private static ExecutorService newDaemonThreadPool(int threads, String threadName) {
        return Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, threadName);
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Loads the data the tokens are made of, for up to a few hundred processes,
     * with four queries.
     */
    private static Collection<ProcessTokenSource> loadSources(List<Integer> ids) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Map<Integer, ProcessTokenSource> sources = new LinkedHashMap<>();
            for (Object[] row : session.createQuery("SELECT p.id, p.title, project.title, ruleset.file "
                    + "FROM Process p LEFT JOIN p.project project LEFT JOIN p.ruleset ruleset "
                    + "WHERE p.id IN (:ids) ORDER BY p.id",
                Object[].class).setParameter("ids", ids).list()) {
                Integer id = (Integer) row[0];
                sources.put(id, new ProcessTokenSource(id, (String) row[1], (String) row[2], (String) row[3],
                        new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
            }
            if (sources.isEmpty()) {
                return sources.values();
            }
            addTexts(session, "SELECT p.id, b.title FROM Batch b JOIN b.processes p WHERE p.id IN (:ids) ORDER BY b.id",
                ids, sources, ProcessTokenSource::batchTitles);
            addTexts(session, "SELECT t.process.id, t.title FROM Task t WHERE t.process.id IN (:ids) ORDER BY t.id",
                ids, sources, ProcessTokenSource::taskTitles);
            addTexts(session,
                "SELECT c.process.id, c.message FROM Comment c WHERE c.process.id IN (:ids) ORDER BY c.id", ids,
                sources, ProcessTokenSource::comments);
            return sources.values();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Runs a query for pairs of process ID and text, such as batch titles, and
     * adds each text to the list in the data of its process that the given
     * function selects, such as {@link ProcessTokenSource#batchTitles()}.
     */
    private static void addTexts(Session session, String hql, List<Integer> ids,
            Map<Integer, ProcessTokenSource> sources, Function<ProcessTokenSource, List<String>> list) {
        for (Object[] row : session.createQuery(hql, Object[].class).setParameter("ids", ids).list()) {
            ProcessTokenSource source = sources.get((Integer) row[0]);
            if (Objects.nonNull(source) && Objects.nonNull(row[1])) {
                list.apply(source).add((String) row[1]);
            }
        }
    }
}
