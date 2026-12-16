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

package org.kitodo.production.forms;

import java.io.Serializable;

import org.kitodo.data.database.enums.DerivationStatus;

/**
 * A source row whose derivation data has problems: errors, which make it
 * incomplete, or warnings, as shown on the system page. This is a class with
 * getters, not a record, as Jakarta EL 5 cannot read records.
 */
public class DerivationFormProblem implements Serializable {
    private final Integer id;
    private final String title;
    private final DerivationStatus status;
    private final String description;

    /**
     * Creates a row to show.
     *
     * @param id
     *            ID of the source row, such as the process ID
     * @param title
     *            title of the source row, may be empty
     * @param status
     *            status of the derived row; {@link DerivationStatus#OK} if it
     *            only has warnings
     * @param description
     *            description of the errors and warnings
     */
    public DerivationFormProblem(Integer id, String title, DerivationStatus status, String description) {
        this.id = id;
        this.title = title;
        this.status = status;
        this.description = description;
    }

    /**
     * Returns the ID of the source row, such as the process ID.
     *
     * @return the ID
     */
    public Integer getId() {
        return id;
    }

    /**
     * Returns the title of the source row.
     *
     * @return the title, may be empty
     */
    public String getTitle() {
        return title;
    }

    /**
     * Returns the status of the derived row: failed, degraded, or OK if it only
     * has warnings.
     *
     * @return the status
     */
    public DerivationStatus getStatus() {
        return status;
    }

    /**
     * Returns the description of the problems: the errors, from the
     * {@code derived_error} column, followed by the warnings, from the
     * {@code derived_warning} column.
     *
     * @return the description
     */
    public String getDescription() {
        return description;
    }
}
