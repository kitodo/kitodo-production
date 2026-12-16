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

import java.util.List;

/**
 * Result of checking one chunk of sources for data that has changed without
 * Kitodo noticing, see
 * {@link Derivation#findSourcesWithChangedExternalData(int, int, int, int)}.
 *
 * @param changedKeys
 *            keys of the sources whose external data has changed
 * @param checked
 *            number of sources that were checked
 * @param skipped
 *            number of sources that could not be checked, because their
 *            external data could not be accessed, or not in time
 * @param lastKey
 *            greatest key of the chunk, after which the check continues
 */
public record ExternalChangeCheck(List<Integer> changedKeys, int checked, int skipped, int lastKey) {
}
