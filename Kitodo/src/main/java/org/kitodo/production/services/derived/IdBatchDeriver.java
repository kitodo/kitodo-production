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

import org.kitodo.data.database.exceptions.DAOException;

/**
 * Derives the rows of a batch of source IDs, for {@link DerivedTableJob}.
 */
@FunctionalInterface
interface IdBatchDeriver {
    void derive(List<Integer> ids) throws DAOException;
}
