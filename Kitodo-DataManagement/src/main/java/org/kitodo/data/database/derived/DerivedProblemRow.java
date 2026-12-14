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

import org.kitodo.data.database.enums.DerivationStatus;

/**
 * What is shown to administrators of a derived row with problems. The derived
 * data itself, such as the search tokens of a process, is not part of it, as it
 * can be several megabytes for a single row.
 *
 * @param id
 *            ID of the source row, such as the process ID
 * @param derivedStatus
 *            status of the row; {@link DerivationStatus#OK} if it only has
 *            warnings
 * @param derivedError
 *            errors found while deriving, or {@code null}
 * @param derivedWarning
 *            known limits of the derived data, or {@code null}
 */
public record DerivedProblemRow(Integer id, DerivationStatus derivedStatus, String derivedError,
        String derivedWarning) {
}
