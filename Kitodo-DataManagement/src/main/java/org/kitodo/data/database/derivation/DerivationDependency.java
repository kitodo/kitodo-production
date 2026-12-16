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
 * Data of another entity that a {@link Derivation} reads, for example the title
 * of the project of a process. When such an entity is saved or removed, the
 * change detector in {@code BaseDAO} compares the attributes before and after,
 * and derives the affected source rows again only if something they depend on
 * has changed.
 *
 * <p>
 * The attributes are HQL paths relative to the entity, for example
 * {@code "title"}. The query returns pairs of entity ID and source ID for the
 * entity IDs in the parameter {@code ids}, for example
 * {@code SELECT x.id, p.id FROM Process p JOIN p.project x WHERE x.id IN (:ids)}.
 *
 * @param entityClass
 *            bean class of the entity
 * @param attributes
 *            attributes the derivation reads, as HQL paths relative to the
 *            entity
 * @param sourceIdsQuery
 *            HQL query returning pairs of entity ID and source ID for the entity
 *            IDs in the parameter {@code ids}
 * @param linksSavedWithEntity
 *            whether saving the entity can change which source rows belong to
 *            it, for example the processes of a batch, which are saved with the
 *            batch. Then the source rows are read before and after each save,
 *            and added or removed ones are derived again. If not, for example
 *            for the processes of a project, which are saved with the
 *            processes, they are only read if the attributes have changed.
 */
public record DerivationDependency(Class<?> entityClass, List<String> attributes, String sourceIdsQuery,
        boolean linksSavedWithEntity) {

    /**
     * Creates a dependency, with an unmodifiable copy of the attributes.
     */
    public DerivationDependency {
        attributes = List.copyOf(attributes);
    }

    /**
     * Creates a dependency on one attribute.
     *
     * @param entityClass
     *            bean class of the entity
     * @param attribute
     *            attribute the derivation reads, as HQL path relative to the
     *            entity
     * @param sourceIdsQuery
     *            HQL query returning pairs of entity ID and source ID for the entity
     *            IDs in the parameter {@code ids}
     * @param linksSavedWithEntity
     *            whether saving the entity can change which source rows belong to
     *            it
     * @return the dependency
     */
    public static DerivationDependency of(Class<?> entityClass, String attribute, String sourceIdsQuery,
            boolean linksSavedWithEntity) {
        return new DerivationDependency(entityClass, List.of(attribute), sourceIdsQuery, linksSavedWithEntity);
    }
}
