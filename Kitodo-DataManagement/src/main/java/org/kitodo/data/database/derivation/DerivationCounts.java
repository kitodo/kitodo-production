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

package org.kitodo.data.database.derivation;

import java.io.Serializable;

/**
 * Numbers of sources of a derivation by the state of their derivation data,
 * see {@link DerivationEngine#countAll()}.
 *
 * @param ok
 *            sources whose data is complete
 * @param degraded
 *            sources whose data is incomplete
 * @param failed
 *            sources whose last derivation failed
 * @param warned
 *            sources whose data is complete, but has warnings
 * @param missing
 *            sources that have not been derived yet; too low while there are
 *            states of sources that no longer exist
 * @param outdated
 *            sources derived by an older version of the derivation logic
 * @param stale
 *            sources that have changed since they were derived
 * @param outdatedOrStale
 *            sources that are outdated or stale, each only once
 */
public record DerivationCounts(long ok, long degraded, long failed, long warned, long missing, long outdated,
        long stale, long outdatedOrStale) implements Serializable {

    /**
     * Returns the number of sources with errors or warnings, as listed by
     * {@link DerivationEngine#getProblems(int, int)}.
     *
     * @return number of sources
     */
    public long problems() {
        return degraded + failed + warned;
    }
}
