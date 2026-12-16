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

package org.kitodo.production.services.derivation;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.commons.collections4.ListUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.derivation.ExternalChangeCheck;
import org.kitodo.data.database.exceptions.DAOException;
import org.springframework.scheduling.support.CronExpression;

/**
 * Keeps the derivation data of one derivation up to date. Each run has up to seven
 * phases.
 *
 * <p>
 * 1. Missing data: derive the sources that have not been derived yet, so that
 * new sources are covered as fast as possible.
 *
 * <p>
 * 2. Outdated data: derive again what was derived by an older version of the
 * derivation logic.
 *
 * <p>
 * 3. Stale data: derive the sources again that have changed, as marked by a
 * change of many sources (see
 * {@link org.kitodo.data.database.persistence.DerivationRegistry#deriveInBackground})
 * or by a full rebuild.
 *
 * <p>
 * 4. Orphaned data, only in a {@linkplain DerivationScope#FULL_CHECK full
 * check}: remove the derivation data of sources that no longer exist, for example
 * because they were deleted in the database without Kitodo.
 *
 * <p>
 * 5. Lost data, only in a full check: if the derivation has stored outputs
 * for fewer sources than were derived, for example because a backup was
 * restored that leaves out the derivation data, find the sources whose output is
 * gone, mark them as stale and derive them again.
 *
 * <p>
 * 6. Incomplete data, only in a full check: derive failed and degraded sources again, as their problem may have
 * been temporary, such as an unreadable file on a network drive. If they fail
 * again, this is only logged at debug level, as it was already reported.
 *
 * <p>
 * 7. Changed external data, only in a full check: derive the sources again
 * that the derivation finds to have changed without Kitodo noticing, for
 * example because a file was changed on the drive.
 *
 * <p>
 * If a full rebuild was requested, the run first marks all sources as stale,
 * so that phase 3 derives all of them again. The derivation data is kept until
 * then. If the run is cancelled, the sources not derived yet stay stale and
 * are derived in the next run.
 *
 * <p>
 * If an optimization was requested, the run first lets the derivation clean
 * up the storage of its outputs, see
 * {@link DerivationEngine#optimizeOutputs()}. A fulltext index keeps the old
 * entries of every changed row, which makes the index larger, and writing and
 * searching slower, for example after a full rebuild. As saves of the sources
 * wait during the clean-up, it is only done when an administrator requests
 * it, or on a schedule of its own, if one is configured.
 */
public class EngineDerivationJob implements DerivationJob {
    private static final Logger logger = LogManager.getLogger(EngineDerivationJob.class);

    /**
     * Number of sources whose external data is checked in one step.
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

    private final DerivationEngine<?> engine;
    private final CronExpression schedule;
    private final CronExpression outputOptimizationSchedule;
    private final AtomicBoolean fullRebuildRequested = new AtomicBoolean();
    private final AtomicBoolean outputOptimizationRequested = new AtomicBoolean();

    /**
     * Creates a job for the derivation data of a derivation.
     *
     * @param engine
     *            engine of the derivation
     * @param schedule
     *            when to check again after startup, or {@code null}
     */
    public EngineDerivationJob(DerivationEngine<?> engine, CronExpression schedule) {
        this(engine, schedule, null);
    }

    /**
     * Creates a job for the derivation data of a derivation, which also cleans
     * up the storage of the derivation data regularly.
     *
     * @param engine
     *            engine of the derivation
     * @param schedule
     *            when to check again after startup, or {@code null}
     * @param outputOptimizationSchedule
     *            when to clean up the storage of the derivation data, or
     *            {@code null} to do so only on request
     */
    public EngineDerivationJob(DerivationEngine<?> engine, CronExpression schedule,
            CronExpression outputOptimizationSchedule) {
        this.engine = engine;
        this.schedule = schedule;
        this.outputOptimizationSchedule = outputOptimizationSchedule;
    }

    @Override
    public String getName() {
        return engine.getName() + " data";
    }

    @Override
    public CronExpression getSchedule() {
        return schedule;
    }

    /**
     * Returns the engine of the derivation whose data this job keeps up to
     * date.
     *
     * @return the engine
     */
    public DerivationEngine<?> getDerivationEngine() {
        return engine;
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

    /**
     * Returns when the job cleans up the storage of the derivation data, see
     * {@link #requestOutputOptimization()}.
     *
     * @return the schedule, or {@code null} if it is only done on request
     */
    public CronExpression getOutputOptimizationSchedule() {
        return outputOptimizationSchedule;
    }

    /**
     * Requests that the next run cleans up the storage of the derivation data.
     */
    public void requestOutputOptimization() {
        outputOptimizationRequested.set(true);
    }

    /**
     * Withdraws a requested clean-up of the storage that has not started yet.
     */
    public void cancelOutputOptimizationRequest() {
        outputOptimizationRequested.set(false);
    }

    /**
     * Returns whether a clean-up of the storage was requested, but has not
     * started yet.
     *
     * @return whether an optimization is pending
     */
    public boolean isOutputOptimizationRequested() {
        return outputOptimizationRequested.get();
    }

    @Override
    public void run(DerivationJobContext context) throws InterruptedException {
        if (outputOptimizationRequested.getAndSet(false)) {
            context.setCurrentStep("optimizeOutputs");
            optimizeOutputs();
        }
        final boolean fullRebuild = fullRebuildRequested.getAndSet(false);
        if (fullRebuild) {
            context.setCurrentStep("markStale");
            try {
                long marked = engine.markAllStale();
                logger.info("Rebuild of {}: {} sources marked as stale", getName(), marked);
            } catch (DAOException | RuntimeException e) {
                fullRebuildRequested.set(true);
                throw new IllegalStateException("cannot mark the sources of " + getName() + " as stale", e);
            }
        }
        context.setCurrentStep("missing");
        deriveAll(engine::getMissingKeys, engine::derive, context);
        context.setCurrentStep("outdated");
        deriveAll(engine::getOutdatedKeys, engine::derive, context);
        context.setCurrentStep("stale");
        deriveAll(engine::getStaleKeys, engine::derive, context);
        if (context.getScope() != DerivationScope.FULL_CHECK) {
            return;
        }
        context.setCurrentStep("orphaned");
        deriveAll(engine::getOrphanedKeys, engine::removeDerivationData, context);
        context.setCurrentStep("lostOutputs");
        deriveLostOutputs(context);
        context.setCurrentStep("incomplete");
        deriveAll(engine::getIncompleteKeys, engine::deriveIncompleteAgain, context);
        context.setCurrentStep("changedExternal");
        deriveSourcesWithChangedExternalData(context);
    }

    /**
     * Derives the sources again whose output is no longer stored, if the
     * derivation has stored outputs for fewer sources than were derived. The
     * sources are first marked as stale, so that the progress of deriving
     * them is shown like that of any other change.
     */
    private void deriveLostOutputs(DerivationJobContext context) throws InterruptedException {
        try {
            if (!engine.hasLostOutputs()) {
                return;
            }
        } catch (DAOException | RuntimeException e) {
            logger.error("Check of {}: cannot compare the derivation data with what was derived", getName(), e);
            return;
        }
        logger.warn("Check of {}: derivation data is missing that was derived before, for example because a backup "
                + "without the derivation data was restored. It is derived again.", getName());
        deriveAll(engine::getKeysWithLostOutput, engine::markStale, context);
        deriveAll(engine::getStaleKeys, engine::derive, context);
    }

    /**
     * Lets the derivation clean up the storage of its outputs. If this fails,
     * the storage only stays as slow as it was, so the run goes on.
     */
    private void optimizeOutputs() {
        final long start = System.nanoTime();
        try {
            if (engine.optimizeOutputs()) {
                logger.info("Optimization of {}: storage cleaned up in {} s", getName(),
                    TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start));
            } else {
                logger.info("Optimization of {}: the storage of the derivation data needs no clean-up", getName());
            }
        } catch (DAOException | RuntimeException e) {
            logger.warn("Optimization of {}: cannot clean up the storage of the derivation data. With a fulltext "
                    + "index, writing and searching get slower with each change until its table is optimized "
                    + "(OPTIMIZE TABLE).",
                getName(), e);
        }
    }

    /**
     * Derives the sources of all IDs that the ID source returns, such as the
     * IDs of sources not derived yet, in steps of the batch size, pausing
     * after each step.
     */
    private void deriveAll(IdBatchSource idSource, IdBatchDeriver deriver, DerivationJobContext context)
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
            throw new IllegalStateException("derivation data not available", e);
        }
    }

    /**
     * Derives the sources again whose external data has changed, as found by
     * the derivation, chunk by chunk. Sources that the derivation could not
     * check, for example because a network drive is not available or does not
     * respond in time, are checked again in the next run.
     */
    private void deriveSourcesWithChangedExternalData(DerivationJobContext context) throws InterruptedException {
        int afterId = 0;
        while (true) {
            final long start = System.nanoTime();
            ExternalChangeCheck check;
            try {
                check = engine.getDerivation().findSourcesWithChangedExternalData(afterId, CHECK_CHUNK_SIZE,
                    context.getCheckThreads(), context.getCheckTimeoutSeconds());
            } catch (DAOException | RuntimeException e) {
                logger.error("Rebuild of {}: cannot check external data", getName(), e);
                return;
            }
            if (Objects.isNull(check)) {
                return;
            }
            if (check.skipped() > 0) {
                logger.warn("Rebuild of {}: the external data of {} sources after ID {} could not be accessed"
                        + " or checked within {} s; they were skipped and are checked again in the next run",
                    getName(), check.skipped(), afterId, context.getCheckTimeoutSeconds());
            }
            context.addChecked(check.checked());
            context.pauseForLoadLimit(start);
            for (List<Integer> chunk : ListUtils.partition(check.changedKeys(), context.getBatchSize())) {
                final long chunkStart = System.nanoTime();
                try {
                    engine.derive(chunk);
                    context.addProcessed(chunk.size());
                } catch (DAOException | RuntimeException e) {
                    logger.error("Rebuild of {}: cannot derive IDs {}", getName(), chunk, e);
                }
                context.pauseForLoadLimit(chunkStart);
            }
            afterId = check.lastKey();
        }
    }
}
