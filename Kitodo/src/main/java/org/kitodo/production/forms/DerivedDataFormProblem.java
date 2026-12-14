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

/**
 * A source row whose derived data is incomplete, with the reason, as shown on
 * the system page. This is a class with getters, not a record, as Jakarta EL 5
 * cannot read records.
 */
public class DerivedDataFormProblem implements Serializable {
    private final Integer id;
    private final String title;
    private final boolean failed;
    private final String error;

    /**
     * Creates an incomplete row to show.
     *
     * @param id
     *            ID of the source row, such as the process ID
     * @param title
     *            title of the source row, may be empty
     * @param failed
     *            whether deriving failed, otherwise the data is degraded
     * @param error
     *            description of the problem
     */
    public DerivedDataFormProblem(Integer id, String title, boolean failed, String error) {
        this.id = id;
        this.title = title;
        this.failed = failed;
        this.error = error;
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
     * Returns whether deriving failed. Otherwise, the data is degraded.
     *
     * @return whether deriving failed
     */
    public boolean isFailed() {
        return failed;
    }

    /**
     * Returns the description of why the derived data is incomplete, from the
     * {@code derived_error} column.
     *
     * @return the description
     */
    public String getError() {
        return error;
    }
}
