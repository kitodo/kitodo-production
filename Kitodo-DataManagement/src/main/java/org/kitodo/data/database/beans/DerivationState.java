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

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import org.kitodo.data.database.derivation.DerivationResult;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.enums.DerivationType;

/**
 * What is kept about the derivation data of one source of one derivation, in the
 * table {@code derivation_state}: which version of the derivation logic
 * derived it, whether it is complete, and whether the source has changed
 * since. The derivation data itself is stored by the derivation, for example in
 * {@link DerivationProcess}.
 *
 * <p>
 * The table can be emptied at any time: then all derivation data is derived
 * again.
 */
@Entity
@Table(name = "derivation_state", indexes = {
    @Index(name = "idx_derivation_state_status_version", columnList = "derivation_type, status, version"),
    @Index(name = "idx_derivation_state_stale", columnList = "derivation_type, stale"),
    @Index(name = "idx_derivation_state_version", columnList = "derivation_type, version"),
    @Index(name = "idx_derivation_state_warning", columnList = "derivation_type, warning") })
@IdClass(DerivationStateId.class)
public class DerivationState {

    @Id
    @Column(name = "derivation_type", columnDefinition = "TINYINT", nullable = false)
    private Integer derivationType;

    @Id
    @Column(name = "source_id", nullable = false)
    private Integer sourceId;

    @Column(name = "version", nullable = false)
    private Integer version;

    @Column(name = "stale", nullable = false)
    private boolean stale;

    @Column(name = "status", columnDefinition = "VARCHAR", nullable = false)
    @Enumerated(EnumType.STRING)
    private DerivationStatus status;

    @Column(name = "error", length = DerivationResult.MAX_MESSAGE_LENGTH)
    private String error;

    @Column(name = "warning", length = DerivationResult.MAX_MESSAGE_LENGTH)
    private String warning;

    @Column(name = "derived_at")
    private Date derivedAt;

    /**
     * Constructor for Hibernate.
     */
    public DerivationState() {
    }

    /**
     * Creates the state of a source that has just been derived.
     *
     * @param derivationType
     *            ID of the derivation, see {@link DerivationType#getId()}
     * @param version
     *            version of the derivation logic
     * @param result
     *            result of the derivation
     */
    public DerivationState(Integer derivationType, int version, DerivationResult<?> result) {
        this.derivationType = derivationType;
        this.sourceId = result.getKey();
        this.version = version;
        this.status = result.getStatus();
        this.error = result.getError();
        this.warning = result.getWarning();
        this.derivedAt = new Date();
    }

    /**
     * Returns the ID of the source, such as the process ID.
     *
     * @return the ID of the source
     */
    public Integer getSourceId() {
        return sourceId;
    }

    /**
     * Returns the version of the derivation logic that derived the data.
     *
     * @return the version
     */
    public Integer getVersion() {
        return version;
    }

    /**
     * Returns whether the source has changed since the data was derived.
     *
     * @return whether the derivation data is stale
     */
    public boolean isStale() {
        return stale;
    }

    /**
     * Returns whether the derivation data is complete.
     *
     * @return the status
     */
    public DerivationStatus getStatus() {
        return status;
    }

    /**
     * Returns the errors found while deriving.
     *
     * @return the errors, or {@code null}
     */
    public String getError() {
        return error;
    }

    /**
     * Returns the known limits of the derivation data.
     *
     * @return the warnings, or {@code null}
     */
    public String getWarning() {
        return warning;
    }

    /**
     * Returns when the data was derived.
     *
     * @return the time
     */
    public Date getDerivedAt() {
        return derivedAt;
    }
}
