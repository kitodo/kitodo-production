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
 * What a run of a {@link EngineDerivationJob} does.
 */
public enum DerivationScope {
    /**
     * Derives only the rows that are known to need it: missing, outdated and
     * stale rows. This is fast, and is used when rows were marked as stale by a
     * change.
     */
    PENDING,

    /**
     * Also derives failed and degraded rows again, and checks all rows for
     * changed external data, such as meta.xml files changed outside of Kitodo.
     * On a network drive, the check can take a long time. Used at startup, on
     * the schedule, and when an administrator starts a check.
     */
    FULL_CHECK
}
