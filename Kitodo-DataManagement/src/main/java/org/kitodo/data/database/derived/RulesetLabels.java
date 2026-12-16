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

package org.kitodo.data.database.derived;

import java.util.Collection;
import java.util.Map;

/**
 * The labels of the metadata keys of a ruleset, as cached by
 * {@link ProcessMetadata}.
 *
 * @param mtime
 *            modification time of the ruleset file when it was read, or
 *            {@code null} if there is no ruleset or the file is missing
 * @param labels
 *            normalized labels by normalized metadata key
 * @param readable
 *            whether the ruleset file could be read
 */
record RulesetLabels(Long mtime, Map<String, Collection<String>> labels, boolean readable) {
}
