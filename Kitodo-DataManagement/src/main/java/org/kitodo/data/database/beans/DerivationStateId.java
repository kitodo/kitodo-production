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

import java.io.Serializable;
import java.util.Objects;

/**
 * Primary key of {@link DerivationState}: the ID of the derivation and
 * the key of the source.
 */
public class DerivationStateId implements Serializable {

    private Integer derivationType;
    private Integer sourceId;

    /**
     * Constructor for Hibernate.
     */
    public DerivationStateId() {
    }

    /**
     * Creates the primary key.
     *
     * @param derivationType
     *            ID of the derivation
     * @param sourceId
     *            key of the source
     */
    public DerivationStateId(Integer derivationType, Integer sourceId) {
        this.derivationType = derivationType;
        this.sourceId = sourceId;
    }

    /**
     * Returns the ID of the derivation.
     *
     * @return the name
     */
    public Integer getDerivationType() {
        return derivationType;
    }

    /**
     * Returns the key of the source.
     *
     * @return the key
     */
    public Integer getSourceId() {
        return sourceId;
    }

    @Override
    public boolean equals(Object object) {
        if (this == object) {
            return true;
        }
        if (!(object instanceof DerivationStateId other)) {
            return false;
        }
        return Objects.equals(derivationType, other.derivationType) && Objects.equals(sourceId, other.sourceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(derivationType, sourceId);
    }
}
