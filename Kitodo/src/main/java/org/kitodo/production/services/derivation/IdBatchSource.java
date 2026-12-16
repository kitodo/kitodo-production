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

import java.util.List;

import org.kitodo.data.database.exceptions.DAOException;

/**
 * Supplies source IDs in batches, ordered by ID, for {@link EngineDerivationJob}.
 */
@FunctionalInterface
interface IdBatchSource {
    /**
     * Returns the next IDs, in ascending order.
     *
     * @param afterId
     *            only IDs greater than this one are returned
     * @param max
     *            maximum number of IDs
     * @return the IDs, empty if there are no more
     * @throws DAOException
     *             if the database cannot be accessed
     */
    List<Integer> getIds(int afterId, int max) throws DAOException;
}
