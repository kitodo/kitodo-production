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

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The labels of the metadata keys of a ruleset, as read by
 * {@link ProcessMetadata}, which caches them if the file could be read.
 *
 * @param mtime
 *            modification time of the ruleset file when it was read, or
 *            {@code null} if there is no ruleset or the file is missing
 * @param labels
 *            normalized labels by normalized metadata key
 * @param readable
 *            whether the ruleset file could be read
 * @param warnings
 *            what was noticed when the ruleset file was read, although the
 *            labels could be read, for example that the file is not valid
 *            UTF-8
 */
record RulesetLabels(Long mtime, Map<String, Collection<String>> labels, boolean readable, List<String> warnings) {
}
