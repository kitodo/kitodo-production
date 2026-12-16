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

package org.kitodo.data.database.enums;

/**
 * Outcome of the derivation of a row of derivation data.
 */
public enum DerivationStatus {

    /**
     * The row was derived completely.
     */
    OK,

    /**
     * The row was derived, but incompletely, for example because a file could
     * not be read. The errors are described in the {@code error}
     * column of the state.
     */
    DEGRADED,

    /**
     * The last derivation of the row failed. The row keeps the data of its last
     * successful derivation, if there was one, so it may be outdated. The error
     * is described in the {@code error} column of the state, and the row is tried
     * again by the background job.
     */
    FAILED
}
