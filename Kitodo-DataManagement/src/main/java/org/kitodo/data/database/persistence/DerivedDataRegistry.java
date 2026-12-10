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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.kitodo.data.database.beans.DerivedBean;
import org.kitodo.data.database.derived.Derivation;
import org.kitodo.data.database.derived.ProcessDerivation;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Knows all tables of derived data. DAOs report changed source rows here, and
 * the registry updates every derived table that depends on them. The background
 * job takes the list of derived tables from here.
 *
 * <p>
 * The derived data of processes is registered by default. Modules that cannot
 * be reached from here, such as the main application, can register further
 * derivations at startup, or replace one for the same bean class.
 */
public final class DerivedDataRegistry {

    private static final Map<Class<?>, DerivedDAO<?>> registered = new LinkedHashMap<>();

    static {
        register(new ProcessDerivation());
    }

    private DerivedDataRegistry() {
    }

    /**
     * Registers a derivation. A derivation for the same bean class is replaced.
     *
     * @param derivation
     *            derivation to register
     * @param <T>
     *            bean class of the derived table
     * @return the DAO of the derived table
     */
    public static synchronized <T extends DerivedBean> DerivedDAO<T> register(Derivation<T> derivation) {
        DerivedDAO<T> dao = new DerivedDAO<>(derivation);
        registered.put(derivation.getBeanClass(), dao);
        return dao;
    }

    /**
     * Returns the DAOs of all derived tables, in the order of registration.
     *
     * @return the DAOs
     */
    public static synchronized List<DerivedDAO<?>> getAll() {
        return new ArrayList<>(registered.values());
    }

    /**
     * Returns the DAO of a derived table.
     *
     * @param beanClass
     *            bean class of the derived table
     * @param <T>
     *            bean class of the derived table
     * @return the DAO
     * @throws IllegalArgumentException
     *             if no derivation is registered for the class
     */
    @SuppressWarnings("unchecked")
    public static synchronized <T extends DerivedBean> DerivedDAO<T> get(Class<T> beanClass) {
        DerivedDAO<?> dao = registered.get(beanClass);
        if (Objects.isNull(dao)) {
            throw new IllegalArgumentException("No derivation registered for " + beanClass.getName());
        }
        return (DerivedDAO<T>) dao;
    }

    /**
     * Updates the derived data of saved source rows. This never fails: errors are
     * logged, and the affected rows are left to the background job.
     *
     * @param sourceClass
     *            bean class of the saved rows
     * @param sourceIds
     *            IDs of the saved rows
     */
    public static void sourcesSaved(Class<?> sourceClass, Collection<Integer> sourceIds) {
        for (DerivedDAO<?> dao : getAll()) {
            if (dao.getDerivation().getSourceClass().equals(sourceClass)) {
                dao.deriveAfterSave(sourceIds);
            }
        }
    }

    /**
     * Removes the derived data of deleted source rows. On MariaDB, foreign keys
     * already do this; the call is for databases without them, such as H2 in the
     * tests.
     *
     * @param sourceClass
     *            bean class of the deleted rows
     * @param sourceIds
     *            IDs of the deleted rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static void sourcesRemoved(Class<?> sourceClass, Collection<Integer> sourceIds) throws DAOException {
        for (DerivedDAO<?> dao : getAll()) {
            if (dao.getDerivation().getSourceClass().equals(sourceClass)) {
                dao.remove(sourceIds);
            }
        }
    }
}
