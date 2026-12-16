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

import org.springframework.scheduling.support.CronExpression;

/**
 * A job of the {@link DerivationService}. Every job runs once at startup, and
 * then on its own schedule. Jobs run one after the other in the same background
 * thread, so they never compete with each other.
 *
 * <p>
 * Tables of derivation data that belong to source rows get a
 * {@link EngineDerivationJob} automatically. Other kinds of derivation data, for
 * example statistics computed every night, implement this interface directly
 * and are added with {@link DerivationService#addJob(DerivationJob)}.
 */
public interface DerivationJob {

    /**
     * Returns a name of the job for log messages and for the derivation data tab
     * of the system page.
     *
     * @return the name
     */
    String getName();

    /**
     * Returns when the job runs again after startup.
     *
     * @return the schedule, or {@code null} to run only at startup
     */
    CronExpression getSchedule();

    /**
     * Runs the job. The job should work in steps and call
     * {@link DerivationJobContext#pauseForLoadLimit(long)} after each step, so
     * that other requests are still served quickly, and so that the job can be
     * stopped. Errors in a step should be logged; an unexpected exception ends
     * this run of the job, but not the background service.
     *
     * @param context
     *            settings, throttling and progress reporting
     * @throws InterruptedException
     *             if the background service is stopped
     */
    void run(DerivationJobContext context) throws InterruptedException;
}
