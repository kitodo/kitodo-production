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
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.beans.DerivedBean;
import org.kitodo.data.database.derived.Derivation;
import org.kitodo.data.database.derived.ProcessDerivation;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Knows all tables of derived data. DAOs report changed source rows here, and
 * the registry updates every derived table that depends on them. The background
 * job ({@code DerivedTableJob} in the main application) takes the list of
 * derived tables from here.
 *
 * <p>
 * Changed source rows are derived in one of two ways:
 * <ul>
 * <li>{@link #deriveSynchronously(Class, Collection)}: in the calling thread,
 * before the method returns. Searches find the change right away, but the
 * request waits until the rows are derived.</li>
 * <li>{@link #deriveInBackground(Class, Collection)}: the rows are only marked
 * as stale, which is fast, and the background job derives them later. Until
 * then, searches find the rows with their old data.</li>
 * </ul>
 * {@link #deriveSynchronouslyOrInBackground(Class, Collection)} chooses by the
 * number of rows: a single row and up to the
 * {@linkplain #setSynchronousLimit(int) synchronous limit} synchronously,
 * otherwise in the background.
 *
 * <p>
 * DAOs do not call this themselves: the {@link DerivedDataChangeDetector} in
 * {@link BaseDAO} finds out which source rows a save or removal affects, from
 * the {@linkplain Derivation#getDependencies() dependencies} of the
 * derivations, and reports them here.
 *
 * <p>
 * The derived data of processes is registered by default. Modules that cannot
 * be reached from here, such as the main application, can register further
 * derivations at startup, or replace one for the same bean class.
 */
public final class DerivedDataRegistry {

    private static final Logger logger = LogManager.getLogger(DerivedDataRegistry.class);

    /**
     * Default of the maximum number of source rows derived synchronously by
     * {@link #deriveSynchronouslyOrInBackground(Class, Collection)}.
     */
    public static final int DEFAULT_SYNCHRONOUS_LIMIT = 20;

    private static final Map<Class<?>, DerivedDAO<?>> daosByBeanClass = new LinkedHashMap<>();

    private static volatile int synchronousLimit = DEFAULT_SYNCHRONOUS_LIMIT;

    private static volatile Consumer<DerivedDAO<?>> backgroundUpdateListener = dao -> { };

    private static volatile Consumer<DerivedDAO<?>> rowsChangedListener = dao -> { };

    static {
        registerDerivation(new ProcessDerivation());
    }

    /**
     * Private constructor to hide the implicit public one.
     */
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
    public static synchronized <T extends DerivedBean> DerivedDAO<T> registerDerivation(Derivation<T> derivation) {
        DerivedDAO<T> dao = new DerivedDAO<>(derivation);
        daosByBeanClass.put(derivation.getBeanClass(), dao);
        return dao;
    }

    /**
     * Returns the DAOs of all derived tables, in the order of registration.
     *
     * @return the DAOs
     */
    public static synchronized List<DerivedDAO<?>> getAllDaos() {
        return new ArrayList<>(daosByBeanClass.values());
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
    public static synchronized <T extends DerivedBean> DerivedDAO<T> getDao(Class<T> beanClass) {
        DerivedDAO<?> dao = daosByBeanClass.get(beanClass);
        if (Objects.isNull(dao)) {
            throw new IllegalArgumentException("No derivation registered for " + beanClass.getName());
        }
        return (DerivedDAO<T>) dao;
    }

    /**
     * Sets the maximum number of source rows that
     * {@link #deriveSynchronouslyOrInBackground(Class, Collection)} derives
     * synchronously. A single row is always derived synchronously; with 0 or 1,
     * all changes of several rows are derived in the background.
     *
     * @param limit
     *            maximum number of rows, at least 0
     */
    public static void setSynchronousLimit(int limit) {
        synchronousLimit = Math.max(0, limit);
    }

    /**
     * Returns the maximum number of source rows that
     * {@link #deriveSynchronouslyOrInBackground(Class, Collection)} derives
     * synchronously.
     *
     * @return maximum number of rows
     */
    public static int getSynchronousLimit() {
        return synchronousLimit;
    }

    /**
     * Sets what happens after rows were marked as stale by
     * {@link #deriveInBackground(Class, Collection)}, for example that the
     * background job is started. Without a listener, the rows are derived in the
     * next run of the background job.
     *
     * @param listener
     *            called with the DAO of each table in which rows were marked
     */
    public static void setBackgroundUpdateListener(Consumer<DerivedDAO<?>> listener) {
        backgroundUpdateListener = Objects.nonNull(listener) ? listener : dao -> { };
    }

    /**
     * Sets what happens after rows of a derived table were written, removed or
     * marked as stale, for example that the rows are counted again. The listener
     * runs on the thread that changed the rows, so it must return quickly.
     *
     * @param listener
     *            called after each change with the DAO of the changed table
     */
    public static void setRowsChangedListener(Consumer<DerivedDAO<?>> listener) {
        rowsChangedListener = Objects.nonNull(listener) ? listener : dao -> { };
    }

    /**
     * Tells the listener that rows of a derived table were changed. An error of
     * the listener never fails the change.
     *
     * @param dao
     *            the DAO of the changed table
     */
    static void notifyRowsChanged(DerivedDAO<?> dao) {
        try {
            rowsChangedListener.accept(dao);
        } catch (RuntimeException e) {
            logger.warn("Could not report changed rows of derived data", e);
        }
    }

    /**
     * Derives the data of changed source rows in the calling thread, before this
     * method returns. Use it for changes of single rows, such as saving a process,
     * so that searches find the change right away. This never fails: errors are
     * logged, and the affected rows are left to the background job.
     *
     * @param sourceClass
     *            bean class of the changed rows
     * @param sourceIds
     *            IDs of the changed rows
     */
    public static void deriveSynchronously(Class<?> sourceClass, Collection<Integer> sourceIds) {
        for (DerivedDAO<?> dao : getAllForSource(sourceClass)) {
            dao.deriveAfterSave(sourceIds);
        }
    }

    /**
     * Marks the derived data of changed source rows as stale, and leaves deriving
     * it to the background job. This returns quickly, also for many rows, but
     * searches find the rows with their old data until the background job has
     * derived them. Depending on the configuration, the background job starts
     * right away or at its next scheduled run. This never fails: errors are
     * logged.
     *
     * @param sourceClass
     *            bean class of the changed rows
     * @param sourceIds
     *            IDs of the changed rows
     */
    public static void deriveInBackground(Class<?> sourceClass, Collection<Integer> sourceIds) {
        for (DerivedDAO<?> dao : getAllForSource(sourceClass)) {
            deriveInBackground(dao, sourceIds);
        }
    }

    /**
     * Marks rows of a table as stale and notifies the listener set with {@link
     * #setBackgroundUpdateListener(Consumer)}. Never fails: errors are logged.
     */
    private static void deriveInBackground(DerivedDAO<?> dao, Collection<Integer> sourceIds) {
        try {
            long marked = dao.markStale(sourceIds);
            logger.debug("Marked {} rows of {} as stale", marked, dao.getTableName());
            backgroundUpdateListener.accept(dao);
        } catch (DAOException | RuntimeException e) {
            logger.error("Could not mark {} rows of {} as stale", sourceIds.size(), dao.getTableName(), e);
        }
    }

    /**
     * Derives the data of changed source rows synchronously, if there is only one
     * or at most {@linkplain #getSynchronousLimit() a few}, or else in the
     * background. See
     * {@link #deriveSynchronously(Class, Collection)} and
     * {@link #deriveInBackground(Class, Collection)}. Use it for changes that may
     * affect many rows. This never fails: errors are logged.
     *
     * @param sourceClass
     *            bean class of the changed rows
     * @param sourceIds
     *            IDs of the changed rows
     */
    public static void deriveSynchronouslyOrInBackground(Class<?> sourceClass, Collection<Integer> sourceIds) {
        for (DerivedDAO<?> dao : getAllForSource(sourceClass)) {
            deriveSynchronouslyOrInBackground(dao, sourceIds);
        }
    }

    /**
     * Like {@link #deriveSynchronouslyOrInBackground(Class, Collection)}, for one
     * derived table. Used by the {@link DerivedDataChangeDetector}.
     */
    static void deriveSynchronouslyOrInBackground(DerivedDAO<?> dao, Collection<Integer> sourceIds) {
        List<Integer> ids = sourceIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return;
        }
        // a single row is always derived synchronously
        if (ids.size() <= Math.max(1, synchronousLimit)) {
            dao.deriveAfterSave(ids);
        } else {
            deriveInBackground(dao, ids);
        }
    }

    /**
     * Removes the derived data of deleted source rows in the calling thread. On
     * MariaDB, foreign keys already do this; the call is for databases without
     * them, such as H2 in the tests.
     *
     * @param sourceClass
     *            bean class of the deleted rows
     * @param sourceIds
     *            IDs of the deleted rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static void removeSynchronously(Class<?> sourceClass, Collection<Integer> sourceIds) throws DAOException {
        for (DerivedDAO<?> dao : getAllForSource(sourceClass)) {
            dao.removeRows(sourceIds);
        }
    }

    /**
     * Returns the DAOs of the derived tables whose source rows are of the given
     * class.
     *
     * @param sourceClass
     *            bean class of the source rows
     * @return the DAOs, may be empty
     */
    static List<DerivedDAO<?>> getAllForSource(Class<?> sourceClass) {
        return getAllDaos().stream().filter(dao -> dao.getDerivation().getSourceClass().equals(sourceClass)).toList();
    }
}
