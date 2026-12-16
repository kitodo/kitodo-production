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

package org.kitodo.data.database.persistence;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.persistence.PersistenceException;

import org.apache.commons.collections4.ListUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hibernate.Hibernate;
import org.hibernate.StatelessSession;
import org.hibernate.proxy.HibernateProxy;
import org.kitodo.data.database.beans.BaseBean;
import org.kitodo.data.database.derivation.Derivation;
import org.kitodo.data.database.derivation.DerivationDependency;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Finds out which derivation data a save or removal in {@link BaseDAO} affects, and
 * has it derived again through the {@link DerivationRegistry}. Saved or removed
 * sources, such as processes, are always derived again or removed. For an
 * entity that a derivation depends on, see {@link Derivation#getDependencies()},
 * the declared attributes are read before and after the save, and its sources
 * are derived again only if the attributes or the links to the sources have
 * changed.
 *
 * <p>
 * The data before the save is read with a stateless session, as a query in the
 * shared session would first write the changes of the object. Detection never
 * makes a save fail: errors are logged, and the scheduled checks catch up.
 * A removal, however, is refused if the sources that depend on the entity
 * cannot be read before: once the entity is removed, nothing can tell anymore
 * which sources still hold its data, so no scheduled check would catch up.
 * Changes made with bulk HQL statements, or with the session directly, bypass
 * {@link BaseDAO} and are not detected.
 */
final class DerivationChangeDetector {
    private static final Logger logger = LogManager.getLogger(DerivationChangeDetector.class);

    /**
     * Maximum number of IDs in one query.
     */
    private static final int CHUNK_SIZE = 1000;

    /**
     * Detector for entities that no derivation depends on.
     */
    private static final DerivationChangeDetector NONE = new DerivationChangeDetector(Object.class, List.of(),
            List.of(), List.of(), new IdentityHashMap<>());

    private final Class<?> entityClass;
    private final List<?> savedObjects;
    private final List<Integer> idsBefore;
    private final List<DerivationEngine<?>> sourceEngines;
    private final Map<DerivationDependency, DerivationEngine<?>> dependentEngines;
    private final Map<DerivationDependency, Map<Integer, List<Object>>> dependencyValuesBefore = new IdentityHashMap<>();
    private final Map<DerivationDependency, Map<Integer, Set<Integer>>> sourceLinksBefore = new IdentityHashMap<>();
    private boolean beforeUnknown;

    /**
     * Creates a detector, see {@link #createForEntityClass(Class, List, List)}.
     */
    private DerivationChangeDetector(Class<?> entityClass, List<?> objects, List<Integer> idsBefore,
            List<DerivationEngine<?>> sourceEngines, Map<DerivationDependency, DerivationEngine<?>> dependencies) {
        this.entityClass = entityClass;
        this.savedObjects = objects;
        this.idsBefore = idsBefore;
        this.sourceEngines = sourceEngines;
        this.dependentEngines = dependencies;
    }

    /**
     * Reads the stored data of objects that are about to be saved, as far as
     * derivations depend on it. Call {@link #afterSave()} after the save has been
     * committed.
     *
     * @param objects
     *            objects to save, all of the same class
     * @return the detector
     */
    static DerivationChangeDetector beforeSave(Collection<?> objects) {
        if (objects.isEmpty()) {
            return NONE;
        }
        List<?> list = new ArrayList<>(objects);
        Class<?> entityClass = getEntityClassWithoutInitializing(list.get(0));
        DerivationChangeDetector detector = createForEntityClass(entityClass, list, getEntityIds(list),
            DerivationRegistry.getDerivations().getAllEngines());
        detector.readDependencyValuesBeforeSave();
        return detector;
    }

    /**
     * Reads the source rows that depend on an entity that is about to be removed.
     * Call {@link #afterRemove()} after the removal has been committed.
     *
     * @param entityClass
     *            class of the entity
     * @param id
     *            ID of the entity
     * @return the detector
     * @throws DAOException
     *             if the dependent source rows cannot be read. The entity must
     *             not be removed then, as its data would stay in their derivation
     *             data unnoticed.
     */
    static DerivationChangeDetector beforeRemove(Class<?> entityClass, Integer id) throws DAOException {
        return beforeRemove(entityClass, id, DerivationRegistry.getDerivations().getAllEngines());
    }

    /**
     * Reads the source rows that depend on an entity that is about to be removed,
     * for the derivations of the given engines, see
     * {@link #beforeRemove(Class, Integer)}.
     */
    static DerivationChangeDetector beforeRemove(Class<?> entityClass, Integer id, List<DerivationEngine<?>> engines)
            throws DAOException {
        if (Objects.isNull(id)) {
            return NONE;
        }
        DerivationChangeDetector detector = createForEntityClass(entityClass, List.of(), List.of(id), engines);
        detector.readSourceLinksBeforeRemoval();
        return detector;
    }

    /**
     * Creates a detector for saved or removed entities of a class, or returns
     * {@link #NONE} if no derivation depends on the class.
     */
    private static DerivationChangeDetector createForEntityClass(Class<?> entityClass, List<?> objects,
            List<Integer> ids, List<DerivationEngine<?>> engines) {
        List<DerivationEngine<?>> sourceEngines = new ArrayList<>();
        Map<DerivationDependency, DerivationEngine<?>> dependencies = new IdentityHashMap<>();
        for (DerivationEngine<?> engine : engines) {
            Derivation<?> derivation = engine.getDerivation();
            if (derivation.getSourceClass().equals(entityClass)) {
                sourceEngines.add(engine);
            }
            for (DerivationDependency dependency : derivation.getDependencies()) {
                if (dependency.entityClass().equals(entityClass)) {
                    dependencies.put(dependency, engine);
                }
            }
        }
        if (sourceEngines.isEmpty() && dependencies.isEmpty()) {
            return NONE;
        }
        return new DerivationChangeDetector(entityClass, objects, ids, sourceEngines, dependencies);
    }

    /**
     * Reads the attributes and source links that derivations depend on before
     * the save. If they cannot be read, all dependent rows are derived again
     * after it.
     */
    private void readDependencyValuesBeforeSave() {
        if (dependentEngines.isEmpty() || idsBefore.isEmpty()) {
            return;
        }
        try {
            for (DerivationDependency dependency : dependentEngines.keySet()) {
                dependencyValuesBefore.put(dependency, readDependencyValues(dependency, idsBefore));
                if (dependency.linksSavedWithEntity()) {
                    sourceLinksBefore.put(dependency, readSourceLinks(dependency, idsBefore));
                }
            }
        } catch (PersistenceException | IllegalArgumentException | IllegalStateException e) {
            logger.warn("Cannot read {} before saving, deriving all of its dependent rows again",
                entityClass.getSimpleName(), e);
            beforeUnknown = true;
        }
    }

    /**
     * Reads the source rows linked to the entity before its removal. Unlike
     * before a save, an error is not tolerated: after the removal the links can
     * no longer be read, so the dependent rows could not be derived again.
     */
    private void readSourceLinksBeforeRemoval() throws DAOException {
        try {
            for (DerivationDependency dependency : dependentEngines.keySet()) {
                sourceLinksBefore.put(dependency, readSourceLinks(dependency, idsBefore));
            }
        } catch (PersistenceException | IllegalArgumentException | IllegalStateException e) {
            logger.error("Cannot read the sources whose derivation data depends on {} {}, so it is not removed",
                entityClass.getSimpleName(), idsBefore, e);
            throw new DAOException(e);
        }
    }

    /**
     * Derives the source rows again whose data has changed by the save. Never
     * fails: errors are logged.
     */
    void afterSave() {
        if (this == NONE) {
            return;
        }
        try {
            DerivationRegistry derivations = DerivationRegistry.getDerivations();
            List<Integer> ids = getEntityIds(savedObjects);
            for (DerivationEngine<?> engine : sourceEngines) {
                derivations.deriveSynchronouslyOrInBackground(engine, ids);
            }
            for (Map.Entry<DerivationDependency, DerivationEngine<?>> entry : dependentEngines.entrySet()) {
                Set<Integer> affected = findAffected(entry.getKey(), ids);
                if (!affected.isEmpty()) {
                    logger.debug("Saving {} {} affects {} sources of {} data", entityClass.getSimpleName(), ids,
                        affected.size(), entry.getValue().getName());
                    derivations.deriveSynchronouslyOrInBackground(entry.getValue(), affected);
                }
            }
        } catch (PersistenceException | IllegalArgumentException | IllegalStateException e) {
            logger.error("Cannot find the derivation data affected by saving {}; the scheduled checks update it",
                entityClass.getSimpleName(), e);
        }
    }

    /**
     * Removes the derivation data of removed source rows, and derives the source rows
     * again that depended on a removed entity. Never fails: errors are logged.
     */
    void afterRemove() {
        if (this == NONE) {
            return;
        }
        for (DerivationEngine<?> engine : sourceEngines) {
            try {
                engine.removeDerivationData(idsBefore);
            } catch (DAOException | RuntimeException e) {
                logger.error("Cannot remove the {} data of {} {}", engine.getName(), entityClass.getSimpleName(),
                    idsBefore, e);
            }
        }
        for (Map.Entry<DerivationDependency, DerivationEngine<?>> entry : dependentEngines.entrySet()) {
            Set<Integer> affected = new LinkedHashSet<>();
            sourceLinksBefore.getOrDefault(entry.getKey(), Map.of()).values().forEach(affected::addAll);
            DerivationRegistry.getDerivations().deriveSynchronouslyOrInBackground(entry.getValue(), affected);
        }
    }

    /**
     * Returns the source rows to derive again: for new entities and entities whose
     * attributes have changed, all source rows linked before or after the save;
     * for the others, only the source rows added or removed by the save.
     */
    private Set<Integer> findAffected(DerivationDependency dependency, List<Integer> ids) {
        Map<Integer, List<Object>> before = dependencyValuesBefore.getOrDefault(dependency, Map.of());
        Map<Integer, List<Object>> after = readDependencyValues(dependency, ids);
        List<Integer> changed = ids.stream().filter(
            id -> beforeUnknown || !before.containsKey(id) || !Objects.equals(before.get(id), after.get(id))).toList();
        Set<Integer> affected = new LinkedHashSet<>();
        if (!dependency.linksSavedWithEntity()) {
            if (!changed.isEmpty()) {
                readSourceLinks(dependency, changed).values().forEach(affected::addAll);
            }
            return affected;
        }
        Map<Integer, Set<Integer>> linksAfter = readSourceLinks(dependency, ids);
        Map<Integer, Set<Integer>> previousLinks = sourceLinksBefore.getOrDefault(dependency, Map.of());
        for (Integer id : ids) {
            Set<Integer> previous = previousLinks.getOrDefault(id, Set.of());
            Set<Integer> current = linksAfter.getOrDefault(id, Set.of());
            if (changed.contains(id)) {
                affected.addAll(previous);
                affected.addAll(current);
            } else {
                addSymmetricDifference(affected, previous, current);
            }
        }
        return affected;
    }

    /**
     * Adds to the result the source row IDs that are in only one of the two
     * sets, for example processes added to or removed from a batch.
     */
    private static void addSymmetricDifference(Set<Integer> result, Set<Integer> first, Set<Integer> second) {
        first.stream().filter(id -> !second.contains(id)).forEach(result::add);
        second.stream().filter(id -> !first.contains(id)).forEach(result::add);
    }

    /**
     * Reads, for each entity ID, the values of the attributes declared in the
     * dependency, as stored in the database.
     */
    private static Map<Integer, List<Object>> readDependencyValues(DerivationDependency dependency, List<Integer> ids) {
        String attributes = String.join(", ", dependency.attributes().stream().map(path -> "x." + path).toList());
        String hql = "SELECT x.id, " + attributes + " FROM " + dependency.entityClass().getSimpleName()
                + " x WHERE x.id IN (:ids)";
        Map<Integer, List<Object>> values = new HashMap<>();
        for (Object[] row : queryInChunks(hql, ids)) {
            values.put((Integer) row[0], Arrays.asList(Arrays.copyOfRange(row, 1, row.length)));
        }
        return values;
    }

    /**
     * Reads, for each entity ID, the IDs of the source rows linked to it, such
     * as the processes of a batch, with the query of the dependency.
     */
    private static Map<Integer, Set<Integer>> readSourceLinks(DerivationDependency dependency, List<Integer> ids) {
        Map<Integer, Set<Integer>> links = new HashMap<>();
        for (Object[] row : queryInChunks(dependency.sourceIdsQuery(), ids)) {
            links.computeIfAbsent((Integer) row[0], id -> new LinkedHashSet<>()).add((Integer) row[1]);
        }
        return links;
    }

    /**
     * Runs an HQL query with the parameter {@code ids} for chunks of the IDs, and
     * returns the rows of all chunks.
     */
    private static List<Object[]> queryInChunks(String hql, List<Integer> ids) {
        List<Object[]> rows = new ArrayList<>();
        try (StatelessSession session = HibernateUtil.openStatelessSession()) {
            for (List<Integer> chunk : ListUtils.partition(ids, CHUNK_SIZE)) {
                rows.addAll(session.createQuery(hql, Object[].class).setParameter("ids", chunk).list());
            }
        }
        return rows;
    }

    /**
     * Returns the entity class of a bean, which may be a Hibernate proxy. An
     * uninitialized proxy is not initialized for this, as it may be detached
     * from its session. {@code Hibernate.getClass()} needs the session in 
     * that case. 
     *
     * @param bean
     *            entity or proxy of an entity
     * @return the entity class
     */
    static Class<?> getEntityClassWithoutInitializing(Object bean) {
        if (bean instanceof HibernateProxy proxy && proxy.getHibernateLazyInitializer().isUninitialized()) {
            return proxy.getHibernateLazyInitializer().getPersistentClass();
        }
        return Hibernate.getClass(bean);
    }

    /**
     * Returns the IDs of the saved entities, leaving out beans without ID.
     */
    private static List<Integer> getEntityIds(List<?> objects) {
        List<Integer> ids = new ArrayList<>(objects.size());
        for (Object object : objects) {
            if (object instanceof BaseBean bean && Objects.nonNull(bean.getId())) {
                ids.add(bean.getId());
            }
        }
        return ids.isEmpty() ? Collections.emptyList() : ids;
    }
}
