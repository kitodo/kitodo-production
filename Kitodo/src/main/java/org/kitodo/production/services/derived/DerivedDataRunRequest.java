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

/**
 * A request to run a job: how fast, and what to do.
 *
 * @param speed
 *            how fast to work
 * @param scope
 *            what to do
 */
public record DerivedDataRunRequest(DerivationSpeed speed, DerivationScope scope) {

    /**
     * A full check that pauses after each step, as run at startup and on the
     * schedule.
     */
    public static final DerivedDataRunRequest SCHEDULED = new DerivedDataRunRequest(DerivationSpeed.SLOW,
            DerivationScope.FULL_CHECK);

    /**
     * Derives only stale, missing and outdated rows, pausing after each step, as
     * started by changes of many source rows.
     */
    public static final DerivedDataRunRequest PENDING_CHANGES = new DerivedDataRunRequest(DerivationSpeed.SLOW,
            DerivationScope.PENDING);

    /**
     * Combines this request with another one for the same job, if the job is
     * already waiting to run: it then does what both requested, and works fast if
     * one of them asked for it.
     *
     * @param other
     *            the other request
     * @return the combined request
     */
    public DerivedDataRunRequest mergeWith(DerivedDataRunRequest other) {
        DerivationSpeed mergedSpeed = speed == DerivationSpeed.FAST || other.speed == DerivationSpeed.FAST
                ? DerivationSpeed.FAST
                : DerivationSpeed.SLOW;
        DerivationScope mergedScope = scope == DerivationScope.FULL_CHECK || other.scope == DerivationScope.FULL_CHECK
                ? DerivationScope.FULL_CHECK
                : DerivationScope.PENDING;
        return new DerivedDataRunRequest(mergedSpeed, mergedScope);
    }
}
