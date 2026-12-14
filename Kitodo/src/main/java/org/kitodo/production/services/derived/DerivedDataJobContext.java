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
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Settings, throttling and progress reporting for a {@link DerivedDataJob}.
 *
 * <p>
 * The speed can be changed and the run can be cancelled while the job runs,
 * from other threads. Both take effect at the next pause: a pause in progress
 * ends early. A cancelled run ends with a {@link CancellationException} from
 * {@link #pauseForLoadLimit(long)} or {@link #sleepUnlessCancelled(long)}.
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
    private volatile long processedBeforeStep;
    private final DerivationScope scope;
    private volatile DerivationSpeed speed;
    private volatile boolean cancelled;

    /**
     * Creates a context for a scheduled run: a full check that pauses after
     * each step.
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
        this(batchSize, load, checkThreads, checkTimeoutSeconds, DerivedDataRunRequest.SCHEDULED);
    }

    /**
     * Creates a context for a requested run.
     *
     * @param batchSize
     *            number of rows to process in one step
     * @param load
     *            share of the time, in percent, that the job works in slow mode
     * @param checkThreads
     *            number of threads for parallel checks, for example of files
     * @param checkTimeoutSeconds
     *            how long to wait for one chunk of parallel checks
     * @param request
     *            speed and scope of the run
     */
    public DerivedDataJobContext(int batchSize, int load, int checkThreads, int checkTimeoutSeconds,
            DerivedDataRunRequest request) {
        this.scope = request.scope();
        this.speed = request.speed();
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
     * Returns what the run does.
     *
     * @return the scope
     */
    public DerivationScope getScope() {
        return scope;
    }

    /**
     * Returns how fast the run works.
     *
     * @return the speed
     */
    public DerivationSpeed getSpeed() {
        return speed;
    }

    /**
     * Changes how fast the run works. A pause in progress is shortened or extended
     * accordingly.
     *
     * @param speed
     *            the new speed
     */
    public synchronized void setSpeed(DerivationSpeed speed) {
        this.speed = speed;
        notifyAll();
    }

    /**
     * Cancels the run. It ends at the next pause; a pause in progress ends at
     * once. A step in progress is finished first.
     */
    public synchronized void cancelRun() {
        cancelled = true;
        notifyAll();
    }

    /**
     * Returns whether the run was cancelled.
     *
     * @return whether it was cancelled
     */
    public boolean isCancelled() {
        return cancelled;
    }

    /**
     * Pauses after a step, so that the job works only for the configured share of
     * the time. The pause grows with the duration of the step: if the server or a
     * network drive is busy, steps take longer, and the job yields more. In fast
     * mode, there is no pause.
     *
     * @param stepStart
     *            {@link System#nanoTime()} at the start of the step
     * @throws InterruptedException
     *             if the background service is stopped
     * @throws CancellationException
     *             if the run was cancelled
     */
    public void pauseForLoadLimit(long stepStart) throws InterruptedException {
        long pauseStart = System.nanoTime();
        long workNanos = pauseStart - stepStart;
        synchronized (this) {
            while (true) {
                throwIfCancelled();
                long pauseNanos = speed == DerivationSpeed.FAST ? 0 : workNanos * (100 - load) / load;
                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(pauseStart + pauseNanos - System.nanoTime());
                if (remainingMillis <= 0) {
                    break;
                }
                wait(remainingMillis);
            }
        }
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    /**
     * Waits for the given time, for example before a failed step is tried again.
     * The wait ends early if the run is cancelled.
     *
     * @param millis
     *            time to wait
     * @throws InterruptedException
     *             if the background service is stopped
     * @throws CancellationException
     *             if the run was cancelled
     */
    public void sleepUnlessCancelled(long millis) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        synchronized (this) {
            while (true) {
                throwIfCancelled();
                long remainingMillis = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
                if (remainingMillis <= 0) {
                    return;
                }
                wait(remainingMillis);
            }
        }
    }

    /**
     * Throws a {@link CancellationException} if the run was cancelled.
     */
    private void throwIfCancelled() {
        if (cancelled) {
            throw new CancellationException("cancelled by an administrator");
        }
    }

    /**
     * Sets the current step, for the job state on the derived data tab of the
     * system page. The user interface shows the translation of the message key
     * {@code derivedData.step.<step>}, or the step itself if there is no such
     * key.
     *
     * @param step
     *            short name of the step, for example "outdated"
     */
    public void setCurrentStep(String step) {
        this.processedBeforeStep = processedCount.get();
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
    public String getCurrentStep() {
        return step;
    }

    /**
     * Adds to the number of rows processed in this run and in the current step.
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
     * Returns the number of rows processed in the current step.
     *
     * @return number of rows
     */
    public long getStepProcessedCount() {
        return processedCount.get() - processedBeforeStep;
    }

    /**
     * Adds to the number of rows checked in this run, for example rows whose
     * meta.xml modification time was compared.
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
