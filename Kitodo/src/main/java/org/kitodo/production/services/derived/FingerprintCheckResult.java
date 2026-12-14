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

import java.util.List;

/**
 * Result of a fingerprint check of a {@link DerivedTableJob}.
 *
 * @param changed
 *            IDs of the rows whose fingerprint has changed
 * @param skipped
 *            number of rows that could not be checked in time
 */
record FingerprintCheckResult(List<Integer> changed, int skipped) {
    /**
     * Returns whether rows were skipped because the check took too long.
     *
     * @return whether the check timed out
     */
    boolean timedOut() {
        return skipped > 0;
    }
}
