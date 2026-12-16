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
 * The derivations of Kitodo, each with the ID under which the state of its
 * derivation data is stored in the column {@code derivation_type} of the table
 * {@code derivation_state}. A new derivation gets a new constant with the next
 * free ID, which is also added to the comment of that column with a database
 * migration. An ID must never be changed or used again for something else.
 */
public enum DerivationType {

    /**
     * The data for the fulltext search of processes.
     */
    PROCESS_INDEX(1, "processIndex");

    private final int id;
    private final String name;

    DerivationType(int id, String name) {
        this.id = id;
        this.name = name;
    }

    /**
     * Returns the ID of the derivation in the database.
     *
     * @return the ID, between 1 and 127
     */
    public int getId() {
        return id;
    }

    /**
     * Returns the name of the derivation, as used in configuration keys and
     * message keys.
     *
     * @return the name, for example "processIndex"
     */
    public String getName() {
        return name;
    }
}
