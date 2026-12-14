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

package org.kitodo.data.database.beans;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Data for the fulltext search of a process, in the table
 * {@code derived_process_index}, computed by
 * {@link org.kitodo.data.database.derived.ProcessIndexDerivation}. The row
 * has the ID of its process, so queries join it with
 * {@code JOIN DerivedProcessIndex d ON d.id = process.id}.
 *
 * <p>
 * The table only holds derived data, so it can be emptied and rebuilt at any
 * time. Whether a row is up to date is kept in {@link DerivationState}.
 */
@Entity
@Table(name = "derived_process_index")
public class DerivedProcessIndex {

    @Id
    @Column(name = "process_id", nullable = false)
    private Integer id;

    /**
     * Search tokens of the process, separated by spaces, see
     * {@link org.kitodo.data.database.derived.ProcessTokens}. On MariaDB and
     * MySQL the column has a FULLTEXT index.
     */
    @Column(name = "tokens", columnDefinition = "mediumtext", nullable = false)
    private String tokens;

    /**
     * Modification time of the meta.xml file the tokens were derived from, in
     * milliseconds, or {@code null} if there was no file. If the file has
     * another time now, it was changed without Kitodo.
     */
    @Column(name = "meta_xml_mtime")
    private Long metaXmlMtime;

    /**
     * Constructor for Hibernate.
     */
    public DerivedProcessIndex() {
    }

    /**
     * Creates the fulltext search data of a process.
     *
     * @param processId
     *            ID of the process
     * @param tokens
     *            search tokens, separated by spaces
     * @param metaXmlMtime
     *            modification time of the meta.xml file in milliseconds, or
     *            {@code null} if there is no file
     */
    public DerivedProcessIndex(Integer processId, String tokens, Long metaXmlMtime) {
        this.id = processId;
        this.tokens = tokens;
        this.metaXmlMtime = metaXmlMtime;
    }

    /**
     * Returns the ID of the process.
     *
     * @return the process ID
     */
    public Integer getId() {
        return id;
    }

    /**
     * Returns the search tokens.
     *
     * @return the tokens, separated by spaces
     */
    public String getTokens() {
        return tokens;
    }

    /**
     * Returns the modification time of the meta.xml file the tokens were
     * derived from.
     *
     * @return the time in milliseconds, or {@code null} if there was no file
     */
    public Long getMetaXmlMtime() {
        return metaXmlMtime;
    }
}
