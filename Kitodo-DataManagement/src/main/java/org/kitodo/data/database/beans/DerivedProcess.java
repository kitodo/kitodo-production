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

import java.util.Collection;
import java.util.Collections;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import org.kitodo.data.database.derived.ProcessTokens;
import org.kitodo.data.database.enums.DerivationStatus;

/**
 * Data derived from a process, its database relations and its meta.xml file,
 * computed by {@link org.kitodo.data.database.derived.ProcessDerivation}. The
 * ID is the process ID. Queries reach it with an entity join, for example
 * {@code JOIN DerivedProcess d ON d.id = process.id}.
 *
 * <p>
 * There is deliberately no association to {@link Process}: an association would
 * either be loaded with every process, or require a proxy. The foreign key with
 * {@code ON DELETE CASCADE} exists in the database (migration V2_148).
 */
@Entity
@Table(name = "derived_process", indexes = {
    @Index(name = "idx_derived_process_status_version", columnList = "derived_status, derived_version"),
    @Index(name = "idx_derived_process_stale", columnList = "derived_stale"),
    @Index(name = "idx_derived_process_version", columnList = "derived_version"),
    @Index(name = "idx_derived_process_warning", columnList = "derived_warning") })
@AttributeOverride(name = "id", column = @Column(name = "process_id", nullable = false))
public class DerivedProcess extends DerivedBean {

    /**
     * Version of the derivation logic for all columns of this table. Increase it
     * whenever the way any derived value is computed changes, for example the token
     * scheme of {@link org.kitodo.data.database.derived.ProcessTokens}, or the
     * definition of another derived column. Rows with a lower version are then
     * regenerated in the background.
     */
    public static final int CURRENT_VERSION = 1;

    /**
     * Search tokens, separated by spaces. Has a FULLTEXT index on MariaDB. See
     * {@link org.kitodo.data.database.derived.ProcessTokens} for the token scheme.
     */
    @Column(name = "tokens", columnDefinition = "mediumtext", nullable = false)
    private String tokens;

    /**
     * Last modification time of meta.xml in milliseconds since the epoch, as seen
     * when the row was derived, or {@code null} if there was no file. If it differs
     * from the current time stamp, the row is regenerated.
     */
    @Column(name = "meta_xml_mtime")
    private Long metaXmlMtime;

    /**
     * Constructor for Hibernate.
     */
    public DerivedProcess() {
    }

    /**
     * Creates a complete row with the current version of the derivation logic.
     *
     * @param processId
     *            ID of the process
     * @param tokens
     *            space-separated search tokens
     * @param metaXmlMtime
     *            modification time of meta.xml, or {@code null}
     */
    public DerivedProcess(Integer processId, String tokens, Long metaXmlMtime) {
        this(processId, tokens, metaXmlMtime, Collections.emptyList());
    }

    /**
     * Creates a row with the current version of the derivation logic, without
     * warnings. If there are errors, the row is marked as degraded.
     *
     * @param processId
     *            ID of the process
     * @param tokens
     *            space-separated search tokens
     * @param metaXmlMtime
     *            modification time of meta.xml, or {@code null}
     * @param errors
     *            errors found while deriving, may be empty
     */
    public DerivedProcess(Integer processId, String tokens, Long metaXmlMtime, Collection<String> errors) {
        this(processId, tokens, metaXmlMtime, errors, Collections.emptyList());
    }

    /**
     * Creates a row with the current version of the derivation logic. If there are
     * errors, the row is marked as degraded; warnings are only recorded.
     *
     * @param processId
     *            ID of the process
     * @param tokens
     *            space-separated search tokens
     * @param metaXmlMtime
     *            modification time of meta.xml, or {@code null}
     * @param errors
     *            errors found while deriving, which may go away, may be empty
     * @param warnings
     *            known limits of the tokens, such as truncated tokens, may be
     *            empty
     */
    public DerivedProcess(Integer processId, String tokens, Long metaXmlMtime, Collection<String> errors,
            Collection<String> warnings) {
        super(processId, CURRENT_VERSION, errors, warnings);
        this.tokens = tokens;
        this.metaXmlMtime = metaXmlMtime;
    }

    /**
     * Creates a failed row, see {@link #createFailed(Integer, String)}.
     */
    private DerivedProcess(Integer processId, String error) {
        super(processId, CURRENT_VERSION, DerivationStatus.FAILED, error);
        this.tokens = ProcessTokens.ALL_ROWS;
    }

    /**
     * Creates a failed row for a process whose data could not be derived. When it
     * is written, an existing row is only marked as failed and keeps its tokens, so
     * the process can still be found with its previous data. Only if there is no
     * row yet is this row stored; it has only the token that every row has, so the
     * process is not found by the search until it is derived successfully, except
     * by searches with only negated filters.
     *
     * @param processId
     *            ID of the process
     * @param error
     *            description of the error
     * @return the row
     */
    public static DerivedProcess createFailed(Integer processId, String error) {
        return new DerivedProcess(processId, error);
    }

    /**
     * Returns the search tokens, separated by spaces.
     *
     * @return the tokens
     */
    public String getTokens() {
        return tokens;
    }

    /**
     * Returns the modification time of meta.xml when the row was derived.
     *
     * @return milliseconds since the epoch, or {@code null} if there was no file
     */
    public Long getMetaXmlMtime() {
        return metaXmlMtime;
    }
}
