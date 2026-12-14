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

package org.kitodo.production.services.derived;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.collections4.ListUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.derived.Derivation;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.springframework.scheduling.support.CronExpression;

/**
 * Keeps one table of derived data up to date. Each run has up to five phases,
 * and a full rebuild adds a clean-up of the fulltext index before the first and
 * after phase 3.
 *
 * <p>
 * 1. Missing rows: create them, so that new source rows are covered as fast as
 * possible.
 *
 * <p>
 * 2. Outdated rows: regenerate rows created by an older version of the
 * derivation logic.
 *
 * <p>
 * 3. Stale rows: regenerate rows whose source data has changed, as marked by a
 * change of many source rows (see
 * {@link org.kitodo.data.database.persistence.DerivedDataRegistry#deriveInBackground})
 * or by a full rebuild.
 *
 * <p>
 * 4. Incomplete rows, only in a {@linkplain DerivationScope#FULL_CHECK full
 * check}: derive failed and degraded rows again, as their problem may have been
 * temporary, such as an unreadable file on a network drive. If they fail again,
 * this is only logged at debug level, as it was already reported.
 *
 * <p>
 * 5. Changed external data, only in a full check: if the derivation has a
 * fingerprint of external data, regenerate rows whose stored fingerprint
 * differs from the current one, for example because a file was changed outside
 * of Kitodo.
 *
 * <p>
 * The fingerprints of external data are read by several threads in parallel: on
 * a network drive, most of the time of a check is spent waiting for the server.
 *
 * <p>
 * If a full rebuild was requested, the run first marks all rows as stale, so
 * that phase 3 derives all of them again. The rows keep their data until then.
 * If the run is cancelled, the rows not derived yet stay stale and are derived
 * in the next run.
 *
 * <p>
 * A full rebuild cleans up the fulltext index of the table twice, see
 * {@link DerivedDAO#cleanUpFulltextIndex()}: the database keeps the old index
 * entries of every changed row, which makes the index larger, and writing and
 * searching slower. The first clean-up, before the rows are marked, removes
 * the entries left by the changes since the last rebuild, so that the rebuild
 * itself is not slowed down by them. The second, when all rows are derived,
 * removes the entries left by the rebuild. Saves wait while the index is
 * cleaned up. If the run is cancelled, the second clean-up is left out.
 */
public class DerivedTableJob implements DerivedDataJob {
    private static final Logger logger = LogManager.getLogger(DerivedTableJob.class);

    /**
     * Number of rows whose fingerprint of external data is checked in one step.
     */
    private static final int CHECK_CHUNK_SIZE = 1000;

    /**
     * Wait after an error before the step is tried again.
     */
    private static final long ERROR_DELAY_MILLIS = TimeUnit.MINUTES.toMillis(1);

    /**
     * Number of attempts for one step before it is skipped.
     */
    private static final int MAX_ATTEMPTS = 3;

    private final DerivedDAO<?> derivedDao;
    private final CronExpression schedule;
    private final AtomicBoolean fullRebuildRequested = new AtomicBoolean();

    /**
     * Creates a job for a table of derived data.
     *
     * @param dao
     *            DAO of the table
     * @param schedule
     *            when to check again after startup, or {@code null}
     */
    public DerivedTableJob(DerivedDAO<?> dao, CronExpression schedule) {
        this.derivedDao = dao;
        this.schedule = schedule;
    }

    @Override
    public String getName() {
        return derivedDao.getDerivation().getName() + " data";
    }

    @Override
    public CronExpression getSchedule() {
        return schedule;
    }

    /**
     * Returns the DAO of the derived table that this job keeps up to date.
     *
     * @return the DAO
     */
    public DerivedDAO<?> getDerivedDao() {
        return derivedDao;
    }

    /**
     * Requests that the next run derives all rows again.
     */
    public void requestFullRebuild() {
        fullRebuildRequested.set(true);
    }

    /**
     * Withdraws a requested full rebuild that has not started yet.
     */
    public void cancelFullRebuildRequest() {
        fullRebuildRequested.set(false);
    }

    /**
     * Returns whether a full rebuild was requested, but has not started yet.
     *
     * @return whether a full rebuild is pending
     */
    public boolean isFullRebuildRequested() {
        return fullRebuildRequested.get();
    }

    @Override
    public void run(DerivedDataJobContext context) throws InterruptedException {
        final boolean fullRebuild = fullRebuildRequested.getAndSet(false);
        if (fullRebuild) {
            context.setCurrentStep("cleanUpFulltextIndex");
            cleanUpFulltextIndex();
            context.setCurrentStep("markStale");
            try {
                long marked = derivedDao.markAllStale();
                logger.info("Rebuild of {}: {} rows marked as stale", getName(), marked);
            } catch (DAOException | RuntimeException e) {
                fullRebuildRequested.set(true);
                throw new IllegalStateException("cannot mark the rows of " + getName() + " as stale", e);
            }
        }
        context.setCurrentStep("missing");
        deriveAll(derivedDao::getIdsWithoutRow, derivedDao::derive, context);
        context.setCurrentStep("outdated");
        deriveAll(derivedDao::getIdsOfOutdatedRows, derivedDao::derive, context);
        context.setCurrentStep("stale");
        deriveAll(derivedDao::getIdsOfStaleRows, derivedDao::derive, context);
        if (fullRebuild) {
            context.setCurrentStep("cleanUpFulltextIndex");
            cleanUpFulltextIndex();
        }
        if (context.getScope() != DerivationScope.FULL_CHECK) {
            return;
        }
        context.setCurrentStep("incomplete");
        deriveAll(derivedDao::getIdsOfIncompleteRows, derivedDao::deriveIncompleteAgain, context);
        if (Objects.nonNull(derivedDao.getDerivation().getFingerprintAttribute())) {
            context.setCurrentStep("changedExternal");
            deriveChangedFingerprints(context);
        }
    }

    /**
     * Cleans up the fulltext index of the table before or after a full rebuild.
     * If this fails, the rebuild only gets slower, so the run goes on.
     */
    private void cleanUpFulltextIndex() {
        final long start = System.nanoTime();
        try {
            if (derivedDao.cleanUpFulltextIndex()) {
                logger.info("Rebuild of {}: fulltext index cleaned up in {} s", getName(),
                    TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start));
            }
        } catch (DAOException | RuntimeException e) {
            logger.warn("Rebuild of {}: cannot clean up the fulltext index. Writing and searching get slower "
                    + "with each rebuild until the table is optimized, for example with OPTIMIZE TABLE {}.",
                getName(), derivedDao.getTableName(), e);
        }
    }

    /**
     * Derives the rows of all IDs that the ID source returns, such as the IDs
     * of missing rows, in steps of the batch size, pausing after each step.
     */
    private void deriveAll(IdBatchSource idSource, IdBatchDeriver deriver, DerivedDataJobContext context)
            throws InterruptedException {
        int afterId = 0;
        int attempts = 0;
        while (true) {
            final long start = System.nanoTime();
            List<Integer> ids;
            try {
                ids = idSource.getIds(afterId, context.getBatchSize());
                if (ids.isEmpty()) {
                    return;
                }
                deriver.derive(ids);
                context.addProcessed(ids.size());
            } catch (DAOException | RuntimeException e) {
                if (++attempts < MAX_ATTEMPTS) {
                    logger.warn("Rebuild of {}: step after ID {} failed, trying again", getName(), afterId, e);
                    context.sleepUnlessCancelled(ERROR_DELAY_MILLIS);
                    continue;
                }
                logger.error("Rebuild of {}: skipping {} rows after ID {}", getName(), context.getBatchSize(), afterId,
                    e);
                ids = fetchNextIds(idSource, afterId, context.getBatchSize());
                if (ids.isEmpty()) {
                    return;
                }
            }
            attempts = 0;
            afterId = ids.get(ids.size() - 1);
            context.pauseForLoadLimit(start);
        }
    }

    /**
     * Returns the next batch of IDs from the ID source, after the given ID.
     * Database errors become an {@link IllegalStateException}.
     */
    private static List<Integer> fetchNextIds(IdBatchSource idSource, int afterId, int max) {
        try {
            return idSource.getIds(afterId, max);
        } catch (DAOException e) {
            throw new IllegalStateException("database not available", e);
        }
    }

    /**
     * Compares the stored fingerprints of external data with the current ones, and
     * derives the rows whose fingerprint has changed. If reading the fingerprints
     * of a chunk takes longer than the time limit, for example because a network
     * drive does not respond, the rest of the chunk is skipped and checked again in
     * the next run, and new threads are used for the next chunk, as the blocked
     * ones may never return.
     */
    private void deriveChangedFingerprints(DerivedDataJobContext context) throws InterruptedException {
        ExecutorService executor = newCheckExecutor(context.getCheckThreads());
        try {
            int afterId = 0;
            while (true) {
                final long start = System.nanoTime();
                List<Object[]> rows;
                try {
                    rows = derivedDao.getFingerprints(afterId, CHECK_CHUNK_SIZE);
                } catch (DAOException | RuntimeException e) {
                    logger.error("Rebuild of {}: cannot read stored fingerprints", getName(), e);
                    return;
                }
                if (rows.isEmpty()) {
                    return;
                }
                FingerprintCheckResult result = findChanged(derivedDao.getDerivation(), rows, executor,
                    context.getCheckThreads(), context.getCheckTimeoutSeconds());
                if (result.timedOut()) {
                    logger.warn(
                        "Rebuild of {}: reading the fingerprints of {} rows after ID {} took longer than {} s;"
                                + " {} rows were skipped and are checked again in the next run",
                        getName(), rows.size(), afterId, context.getCheckTimeoutSeconds(), result.skipped());
                    executor.shutdownNow();
                    executor = newCheckExecutor(context.getCheckThreads());
                }
                context.addChecked(rows.size() - result.skipped());
                context.pauseForLoadLimit(start);
                for (List<Integer> chunk : ListUtils.partition(result.changed(), context.getBatchSize())) {
                    final long chunkStart = System.nanoTime();
                    try {
                        derivedDao.derive(chunk);
                        context.addProcessed(chunk.size());
                    } catch (DAOException | RuntimeException e) {
                        logger.error("Rebuild of {}: cannot derive IDs {}", getName(), chunk, e);
                    }
                    context.pauseForLoadLimit(chunkStart);
                }
                afterId = (Integer) rows.get(rows.size() - 1)[0];
            }
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Creates a thread pool of daemon threads for fingerprint checks.
     */
    private static ExecutorService newCheckExecutor(int threads) {
        return Executors.newFixedThreadPool(threads, runnable -> {
            Thread checker = new Thread(runnable, "DerivedData-check");
            checker.setDaemon(true);
            return checker;
        });
    }

    /**
     * Reads the current fingerprints of external data of the given rows with
     * several threads in parallel, and returns the IDs of the rows whose
     * fingerprint differs from the stored one. Waits at most the given time; the
     * threads that are not finished by then are interrupted and their rows are
     * counted as skipped.
     *
     * @param derivation
     *            derivation that reads the fingerprints
     * @param rows
     *            pairs of ID and stored fingerprint
     * @param executor
     *            threads to check with
     * @param threads
     *            number of threads
     * @param timeoutSeconds
     *            time limit for all rows
     * @return the changed IDs, and whether and how many rows were skipped
     */
    static FingerprintCheckResult findChanged(Derivation<?> derivation, List<Object[]> rows,
            ExecutorService executor, int threads, int timeoutSeconds) throws InterruptedException {
        List<List<Object[]>> parts = ListUtils.partition(rows, (rows.size() + threads - 1) / threads);
        List<Future<List<Integer>>> futures = new ArrayList<>();
        for (List<Object[]> part : parts) {
            futures.add(executor.submit(() -> {
                List<Integer> changed = new ArrayList<>();
                for (Object[] row : part) {
                    Integer id = (Integer) row[0];
                    if (!Objects.equals(row[1], derivation.readCurrentFingerprint(id))) {
                        changed.add(id);
                    }
                }
                return changed;
            }));
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        List<Integer> changed = new ArrayList<>();
        int skipped = 0;
        for (int i = 0; i < futures.size(); i++) {
            Future<List<Integer>> future = futures.get(i);
            try {
                changed.addAll(future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
            } catch (TimeoutException e) {
                future.cancel(true);
                skipped += parts.get(i).size();
            } catch (ExecutionException e) {
                throw new IllegalStateException(e.getCause());
            }
        }
        return new FingerprintCheckResult(changed, skipped);
    }
}
