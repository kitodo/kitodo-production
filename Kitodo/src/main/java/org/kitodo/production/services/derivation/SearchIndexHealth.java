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
 * Stores counts on how complete the derived process data used by the search
 * is, counted at one moment.
 *
 * @param sourceCount
 *            number of processes
 * @param pendingCount
 *            number of processes whose derived row is missing, stale or
 *            outdated
 * @param errorCount
 *            number of derived process rows that are degraded or failed
 */
public record SearchIndexHealth(long sourceCount, long pendingCount, long errorCount) {

    /**
     * Before the first count, or if counting fails: nothing to tell.
     */
    public static final SearchIndexHealth UNKNOWN = new SearchIndexHealth(0, 0, 0);

    /**
     * Returns whether derived rows have errors, so that some objects cannot be
     * found completely.
     *
     * @return whether there are errors
     */
    public boolean hasErrors() {
        return errorCount > 0;
    }

    /**
     * Returns whether derived rows are waiting to be updated.
     *
     * @return whether rows are pending
     */
    public boolean isUpdating() {
        return sourceCount > 0 && pendingCount > 0;
    }

    /**
     * Returns the share of source rows whose derived row is current, rounded
     * down, so that 100 is only reached when nothing is pending.
     *
     * @return percentage from 0 to 100
     */
    public int getCurrentPercent() {
        if (sourceCount <= 0) {
            return 100;
        }
        long current = Math.max(0, sourceCount - pendingCount);
        return (int) (current * 100 / sourceCount);
    }
}
