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
import java.util.function.Function;

import jakarta.persistence.PersistenceException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hibernate.Session;
import org.kitodo.data.database.beans.Batch;
import org.kitodo.data.database.beans.Comment;
import org.kitodo.data.database.beans.DerivedProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Project;
import org.kitodo.data.database.beans.Ruleset;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.HibernateUtil;

/**
 * Computes the rows of {@link DerivedProcess}: the search tokens of a process,
 * from its database relations and its meta.xml file. The modification time of
 * meta.xml is the fingerprint of the external data, so changes made to the file
 * outside of Kitodo are found by the background job.
 */
public class ProcessDerivation implements Derivation<DerivedProcess> {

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

    private static final Logger logger = LogManager.getLogger(ProcessDerivation.class);

    private static final int DEFAULT_INGEST_THREADS = 4;
    private static final int DEFAULT_INGEST_TIMEOUT_SECONDS = 60;

    private final Function<ProcessTokenSource, DerivedProcess> rowComputer;
    private volatile int ingestThreads = DEFAULT_INGEST_THREADS;
    private volatile int ingestTimeoutSeconds = DEFAULT_INGEST_TIMEOUT_SECONDS;

    /**
     * Creates the derivation of process data.
     */
    public ProcessDerivation() {
        this.rowComputer = ProcessDerivation::computeRow;
    }

    /**
     * Creates the derivation with another way to compute a row, for tests that
     * simulate slow or hanging files.
     */
    ProcessDerivation(Function<ProcessTokenSource, DerivedProcess> rowComputer) {
        this.rowComputer = rowComputer;
    }

    @Override
    public Class<DerivedProcess> getBeanClass() {
        return DerivedProcess.class;
    }

    @Override
    public Class<?> getSourceClass() {
        return Process.class;
    }

    @Override
    public int getCurrentVersion() {
        return DerivedProcess.CURRENT_VERSION;
    }

    /**
     * Sets how many threads read the meta.xml files, and how many seconds to wait
     * for the next file to be read.
     */
    @Override
    public void setIngestOptions(int threads, int timeoutSeconds) {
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
    public List<DerivedProcess> derive(List<Integer> processIds) throws DAOException, InterruptedException {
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
    List<DerivedProcess> computeRows(List<ProcessTokenSource> sources) throws InterruptedException {
        if (sources.isEmpty()) {
            return List.of();
        }
        int timeoutSeconds = ingestTimeoutSeconds;
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(ingestThreads, sources.size()),
            runnable -> {
                Thread reader = new Thread(runnable, "DerivedData-read");
                reader.setDaemon(true);
                return reader;
            });
        Map<Integer, DerivedProcess> rows = new HashMap<>();
        try {
            CompletionService<DerivedProcess> completion = new ExecutorCompletionService<>(executor);
            for (ProcessTokenSource source : sources) {
                completion.submit(() -> computeRowSafely(source));
            }
            while (rows.size() < sources.size()) {
                Future<DerivedProcess> finished = completion.poll(timeoutSeconds, TimeUnit.SECONDS);
                if (Objects.isNull(finished)) {
                    logger.warn("No meta.xml file could be read for {} seconds, {} processes are derived again "
                            + "in the next run", timeoutSeconds, sources.size() - rows.size());
                    break;
                }
                DerivedProcess row = getResult(finished);
                rows.put(row.getId(), row);
            }
        } finally {
            executor.shutdownNow();
        }
        List<DerivedProcess> result = new ArrayList<>(sources.size());
        for (ProcessTokenSource source : sources) {
            DerivedProcess row = rows.get(source.id());
            result.add(Objects.nonNull(row) ? row
                    : createFailedRow(source.id(),
                        "reading meta.xml did not finish within " + timeoutSeconds + " seconds"));
        }
        return result;
    }

    /**
     * Computes the row of a process; a runtime exception makes it a failed row.
     */
    private DerivedProcess computeRowSafely(ProcessTokenSource source) {
        try {
            return rowComputer.apply(source);
        } catch (RuntimeException e) {
            return createFailedRow(source.id(), Derivation.describeException(e));
        }
    }

    /**
     * Returns the row computed by a reader thread, rethrowing errors such as
     * {@link OutOfMemoryError}.
     */
    private static DerivedProcess getResult(Future<DerivedProcess> finished) throws InterruptedException {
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
    private static DerivedProcess computeRow(ProcessTokenSource source) {
        ProcessTokens tokens = ProcessTokens.of(source);
        return new DerivedProcess(source.id(), tokens.getTokens(), tokens.getMetaXmlMtime(), tokens.getErrors(),
            tokens.getWarnings());
    }

    @Override
    public DerivedProcess createFailedRow(Integer processId, String error) {
        return DerivedProcess.createFailed(processId, error);
    }

    /**
     * Returns the data of other entities that the search data of a process is
     * made of, see {@link #loadSources(List)}.
     */
    @Override
    public List<DerivationDependency> getDependencies() {
        return DEPENDENCIES;
    }

    @Override
    public String getFingerprintAttribute() {
        return "metaXmlMtime";
    }

    /**
     * Returns the modification time of the meta.xml file of the process. The times
     * are compared for difference, not for "newer", because restoring a backup can
     * make a file older, and some file systems store times only in steps of 2
     * seconds.
     */
    @Override
    public Object readCurrentFingerprint(Integer processId) {
        return ProcessTokens.getModificationTime(ProcessTokens.getMetaXmlPath(processId));
    }

    @Override
    public String getName() {
        return "process";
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
