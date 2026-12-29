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

/**
 * How fast a run of a {@link DerivationJob} works.
 */
public enum DerivationSpeed {
    /**
     * Pauses after each step, as set by {@code derivation.background.slowMode.load},
     * so that users of a live system are not slowed down. Scheduled runs and runs
     * started by changes always work slowly.
     */
    SLOW,

    /**
     * Does not pause, to derive the data as fast as possible, for example on a
     * new installation without users.
     */
    FAST
}
