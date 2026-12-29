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
 * The data of a process that its search tokens are made of, except for the
 * meta.xml file, which is read from disk. It is loaded with a few projection
 * queries for many processes at once, see {@link ProcessIndexDerivation}.
 *
 * @param id
 *            process ID
 * @param title
 *            process title
 * @param projectTitle
 *            project title, may be {@code null}
 * @param rulesetFile
 *            file name of the ruleset, may be {@code null}
 * @param batchTitles
 *            titles of the batches the process belongs to
 * @param taskTitles
 *            titles of the tasks of the process
 * @param comments
 *            comment messages
 */
public record ProcessTokenSource(Integer id, String title, String projectTitle, String rulesetFile,
        List<String> batchTitles, List<String> taskTitles, List<String> comments) {
}
