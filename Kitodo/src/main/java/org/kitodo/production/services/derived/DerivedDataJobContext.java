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

import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Settings, throttling and progress reporting for a {@link DerivedDataJob}.
 */
public class DerivedDataJobContext {

    private final int batchSize;
    private final int load;
    private final int checkThreads;
    private final int checkTimeoutSeconds;
    private final AtomicLong processedCount = new AtomicLong();
    private final AtomicLong checkedCount = new AtomicLong();
    private volatile String step = "";
    private volatile Instant stepSince = Instant.now();

    /**
     * Creates a context.
     *
     * @param batchSize
     *            number of rows to process in one step
     * @param load
     *            share of the time, in percent, that the job works
     * @param checkThreads
     *            number of threads for parallel checks, for example of files
     * @param checkTimeoutSeconds
     *            how long to wait for one chunk of parallel checks
     */
    public DerivedDataJobContext(int batchSize, int load, int checkThreads, int checkTimeoutSeconds) {
        this.batchSize = Math.max(1, batchSize);
        this.load = Math.min(100, Math.max(1, load));
        this.checkThreads = Math.max(1, checkThreads);
        this.checkTimeoutSeconds = Math.max(1, checkTimeoutSeconds);
    }

    /**
     * Returns the number of rows to process in one step.
     *
     * @return the batch size
     */
    public int getBatchSize() {
        return batchSize;
    }

    /**
     * Returns the number of threads for parallel checks.
     *
     * @return the number of threads
     */
    public int getCheckThreads() {
        return checkThreads;
    }

    /**
     * Returns how long to wait for one chunk of parallel checks. If they take
     * longer, for example because a network drive does not respond, the chunk is
     * skipped.
     *
     * @return the time limit in seconds
     */
    public int getCheckTimeoutSeconds() {
        return checkTimeoutSeconds;
    }

    /**
     * Pauses after a step, so that the job works only for the configured share of
     * the time. The pause grows with the duration of the step: if the server or a
     * network drive is busy, steps take longer, and the job yields more.
     *
     * @param stepStart
     *            {@link System#nanoTime()} at the start of the step
     * @throws InterruptedException
     *             if the background service is stopped
     */
    public void pauseAfter(long stepStart) throws InterruptedException {
        long workNanos = System.nanoTime() - stepStart;
        long pauseMillis = TimeUnit.NANOSECONDS.toMillis(workNanos * (100 - load) / load);
        if (pauseMillis > 0) {
            Thread.sleep(pauseMillis);
        } else if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    /**
     * Sets the current step, for status displays. The user interface shows the
     * translation of the message key {@code derivedData.step.<step>}, or the
     * step itself if there is no such key.
     *
     * @param step
     *            short name of the step, for example "outdated"
     */
    public void setStep(String step) {
        this.step = step;
        this.stepSince = Instant.now();
    }

    /**
     * Returns when the current step started. A step that runs much longer than
     * usual may hang, for example on a network drive.
     *
     * @return start of the step
     */
    public Instant getStepSince() {
        return stepSince;
    }

    /**
     * Returns the current step.
     *
     * @return short name of the step
     */
    public String getStep() {
        return step;
    }

    /**
     * Counts processed rows.
     *
     * @param count
     *            number of rows
     */
    public void addProcessed(long count) {
        processedCount.addAndGet(count);
    }

    /**
     * Returns the number of rows processed in this run.
     *
     * @return number of rows
     */
    public long getProcessedCount() {
        return processedCount.get();
    }

    /**
     * Counts checked rows, for example rows whose files were checked.
     *
     * @param count
     *            number of rows
     */
    public void addChecked(long count) {
        checkedCount.addAndGet(count);
    }

    /**
     * Returns the number of rows checked in this run.
     *
     * @return number of rows
     */
    public long getCheckedCount() {
        return checkedCount.get();
    }
}
