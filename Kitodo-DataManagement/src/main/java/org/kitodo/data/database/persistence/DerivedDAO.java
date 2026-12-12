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
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import jakarta.persistence.PersistenceException;
import jakarta.persistence.Table;

import org.apache.commons.collections4.ListUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hibernate.Session;
import org.hibernate.StatelessSession;
import org.hibernate.Transaction;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.LockAcquisitionException;
import org.kitodo.data.database.beans.DerivedBean;
import org.kitodo.data.database.derived.Derivation;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Reads and writes a table of derived data. Everything specific to the table
 * comes from its {@link Derivation}: which bean, which source table, how to
 * compute the rows, and whether there is a fingerprint of external data.
 *
 * <p>
 * Rows are derived under a lock per derived table, held from reading the source
 * data until the rows are written. Otherwise, a row computed from old data
 * could be written after a row computed from new data: for example, the
 * background job reads a process, a user saves a change and its row is written,
 * and then the background job writes its row with the old data. With the lock,
 * the derivation after a save always reads after any write in progress, so the
 * last row written is computed from the latest data. The lock is fair, so a
 * waiting save goes before the next chunk of the background job. It only works
 * within one Kitodo instance, which is the only supported setup.
 *
 * @param <T>
 *            bean class of the derived table
 */
public class DerivedDAO<T extends DerivedBean> {
    private static final Logger logger = LogManager.getLogger(DerivedDAO.class);

    /**
     * Maximum number of rows computed and written at once.
     */
    private static final int LOAD_CHUNK_SIZE = 500;

    /**
     * Number of attempts to write rows, if other threads write the same rows at the
     * same time.
     */
    private static final int WRITE_ATTEMPTS = 3;

    /**
     * Number of rows deleted in one statement.
     */
    private static final int DELETE_CHUNK_SIZE = 1000;

    /**
     * Range of IDs marked as outdated in one statement.
     */
    private static final int MARK_CHUNK_SIZE = 10_000;

    /**
     * One lock per derived table, shared by all DAOs of the table.
     */
    private static final Map<Class<?>, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private final Derivation<T> derivation;
    private final String beanEntity;
    private final String sourceEntity;
    private final ReentrantLock lock;

    /**
     * Creates a DAO for the table of a derivation.
     *
     * @param derivation
     *            the derivation
     */
    public DerivedDAO(Derivation<T> derivation) {
        this.derivation = derivation;
        // entity names of the mapped classes, used in HQL; not user input
        this.beanEntity = derivation.getBeanClass().getSimpleName();
        this.sourceEntity = derivation.getSourceClass().getSimpleName();
        this.lock = LOCKS.computeIfAbsent(derivation.getBeanClass(), beanClass -> new ReentrantLock(true));
    }

    /**
     * Returns the derivation of this table.
     *
     * @return the derivation
     */
    public Derivation<T> getDerivation() {
        return derivation;
    }

    /**
     * Returns the name of the derived table in the database.
     *
     * @return the table name, from the {@link Table} annotation of the bean
     */
    public String getTableName() {
        Table table = derivation.getBeanClass().getAnnotation(Table.class);
        return Objects.nonNull(table) && !table.name().isEmpty() ? table.name()
                : derivation.getBeanClass().getSimpleName();
    }

    /**
     * Derives the rows for the given source IDs and stores them. The source data is
     * read from the database, so this must be called after changes to it have been
     * committed. For each chunk of IDs, the rows are computed by the derivation and
     * then written in one short transaction.
     *
     * @param sourceIds
     *            IDs of the source rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public void derive(Collection<Integer> sourceIds) throws DAOException {
        deriveAndStore(sourceIds, Level.WARN);
    }

    /**
     * Derives incomplete rows again, and stores them. Like
     * {@link #derive(Collection)}, but rows that fail again are only logged at
     * debug level, as they were already reported.
     *
     * @param sourceIds
     *            IDs of the source rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public void deriveIncompleteAgain(Collection<Integer> sourceIds) throws DAOException {
        deriveAndStore(sourceIds, Level.DEBUG);
    }

    private void deriveAndStore(Collection<Integer> sourceIds, Level failureLevel) throws DAOException {
        List<Integer> ids = sourceIds.stream().filter(Objects::nonNull).distinct().toList();
        for (List<Integer> chunk : ListUtils.partition(ids, LOAD_CHUNK_SIZE)) {
            List<T> rows;
            lock.lock();
            try {
                rows = computeIsolated(chunk);
                write(rows);
            } finally {
                lock.unlock();
            }
            for (T row : rows) {
                if (row.getDerivedStatus() == DerivationStatus.FAILED) {
                    logger.log(failureLevel, "Could not derive {} data for ID {}: {}", derivation.getName(),
                        row.getId(), row.getDerivedError());
                }
            }
            logger.debug("Derived {} data of {} rows", derivation.getName(), rows.size());
        }
    }

    /**
     * Computes the rows of a chunk. If the derivation fails for the chunk with an
     * unexpected error, the rows are computed one by one, so that only the rows
     * that cause the error are stored as failed. Database errors are not isolated,
     * as they are not caused by a row.
     */
    private List<T> computeIsolated(List<Integer> chunk) throws DAOException {
        try {
            return derivation.derive(chunk);
        } catch (RuntimeException chunkFailure) {
            logger.debug("Deriving {} data of {} rows failed, deriving them one by one", derivation.getName(),
                chunk.size(), chunkFailure);
            List<T> rows = new ArrayList<>(chunk.size());
            for (Integer id : chunk) {
                try {
                    rows.addAll(derivation.derive(List.of(id)));
                } catch (RuntimeException e) {
                    rows.add(derivation.failed(id, Derivation.describe(e)));
                }
            }
            return rows;
        }
    }

    /**
     * Derives the rows for the given source IDs and stores them, but never fails.
     * This is used after saving: the source has been saved, so the save must not be
     * reported as failed. If deriving fails, the error is logged and the rows are
     * removed, so that the background job creates them again.
     *
     * @param sourceIds
     *            IDs of the source rows
     */
    public void deriveAfterSave(Collection<Integer> sourceIds) {
        try {
            derive(sourceIds);
        } catch (DAOException | RuntimeException e) {
            logger.error("Could not derive {} data for IDs {}", derivation.getName(), sourceIds, e);
            String error = Derivation.describe(e);
            Map<Integer, String> errors = new LinkedHashMap<>();
            sourceIds.stream().filter(Objects::nonNull).forEach(id -> errors.put(id, error));
            try {
                markFailed(errors);
            } catch (DAOException | RuntimeException markException) {
                logger.error("Could not mark {} data for IDs {} as failed", derivation.getName(), sourceIds,
                    markException);
            }
        }
    }

    /**
     * Marks rows as failed, keeping the data of their last successful derivation,
     * so that the source rows can still be found with it. Where there is no row
     * yet, an empty failed row is created. Failed rows are tried again by the
     * background job.
     *
     * @param errors
     *            description of the error for each source ID
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public void markFailed(Map<Integer, String> errors) throws DAOException {
        List<T> rows = new ArrayList<>(errors.size());
        errors.forEach((id, error) -> rows.add(derivation.failed(id, error)));
        lock.lock();
        try {
            write(rows);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Stores a row as it is, without computing it. This is for tests, and for rows
     * computed elsewhere.
     *
     * @param row
     *            the row
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public void save(T row) throws DAOException {
        lock.lock();
        try {
            write(List.of(row));
        } finally {
            lock.unlock();
        }
    }

    /**
     * Writes rows in one transaction with {@link StatelessSession#upsert(Object)},
     * which updates an existing row or inserts a new one. Failed rows only mark an
     * existing row as failed, keeping its data. Within Kitodo, the lock prevents
     * concurrent writes of the same table. If something else writes the same rows
     * at the same time anyway, the database may roll back the transaction (on
     * MariaDB with a deadlock, elsewhere with a duplicate key); then the
     * transaction is repeated, up to {@value #WRITE_ATTEMPTS} times in all.
     */
    private void write(List<T> rows) throws DAOException {
        if (rows.isEmpty()) {
            return;
        }
        for (int attempt = 1;; attempt++) {
            try {
                upsert(rows);
                return;
            } catch (LockAcquisitionException | ConstraintViolationException e) {
                if (attempt >= WRITE_ATTEMPTS) {
                    throw new DAOException(e);
                }
                logger.debug("Concurrent write of {} data, attempt {} of {}", derivation.getName(), attempt + 1,
                    WRITE_ATTEMPTS);
            } catch (PersistenceException e) {
                throw new DAOException(e);
            }
        }
    }

    private void upsert(List<T> rows) {
        try (StatelessSession session = HibernateUtil.openStatelessSession()) {
            Transaction transaction = session.beginTransaction();
            try {
                for (T row : rows) {
                    if (row.getDerivedStatus() == DerivationStatus.FAILED) {
                        markFailedInSession(session, row);
                    } else {
                        session.upsert(row);
                    }
                }
                transaction.commit();
            } catch (RuntimeException e) {
                if (transaction.isActive()) {
                    transaction.rollback();
                }
                throw e;
            }
        }
    }

    /**
     * Marks an existing row as failed, keeping its data, or inserts the given empty
     * failed row if there is none.
     */
    private void markFailedInSession(StatelessSession session, T failedRow) {
        int updated = session
                .createMutationQuery(
                    "UPDATE " + beanEntity + " SET derivedStatus = :failed, derivedError = :error WHERE id = :id")
                .setParameter("failed", DerivationStatus.FAILED).setParameter("error", failedRow.getDerivedError())
                .setParameter("id", failedRow.getId()).executeUpdate();
        if (updated == 0) {
            session.upsert(failedRow);
        }
    }

    /**
     * Removes the rows with the given IDs.
     *
     * @param sourceIds
     *            IDs of the source rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public void remove(Collection<Integer> sourceIds) throws DAOException {
        List<Integer> ids = sourceIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return;
        }
        lock.lock();
        try (Session session = HibernateUtil.getSession()) {
            Transaction transaction = session.beginTransaction();
            for (List<Integer> chunk : ListUtils.partition(ids, DELETE_CHUNK_SIZE)) {
                session.createMutationQuery("DELETE FROM " + beanEntity + " WHERE id IN (:ids)")
                        .setParameter("ids", chunk).executeUpdate();
            }
            transaction.commit();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the row with the given ID.
     *
     * @param sourceId
     *            ID of the source row
     * @return the row, or {@code null} if there is none
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public T getById(Integer sourceId) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            return session.get(derivation.getBeanClass(), sourceId);
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Returns a page of incomplete rows, failed or degraded, in ascending order of
     * the IDs, for example to show their errors.
     *
     * @param first
     *            number of incomplete rows to skip
     * @param max
     *            maximum number of rows
     * @return the rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<T> getIncompleteRows(int first, int max) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            return new ArrayList<>(session
                    .createQuery("FROM " + beanEntity + " d WHERE d.derivedStatus <> :ok ORDER BY d.id",
                        derivation.getBeanClass())
                    .setParameter("ok", DerivationStatus.OK).setFirstResult(first).setMaxResults(max).list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Counts the incomplete rows, failed or degraded.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countIncomplete() throws DAOException {
        return count("SELECT COUNT(*) FROM " + beanEntity + " d WHERE d.derivedStatus <> :ok",
            Map.of("ok", DerivationStatus.OK));
    }

    /**
     * Returns IDs of source rows that have no derived row yet, in ascending order.
     *
     * @param afterId
     *            only IDs greater than this one are returned
     * @param max
     *            maximum number of IDs
     * @return source IDs
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getIdsWithoutRow(int afterId, int max) throws DAOException {
        return getIds("SELECT s.id FROM " + sourceEntity + " s WHERE s.id > :afterId AND NOT EXISTS "
                + "(SELECT 1 FROM " + beanEntity + " d WHERE d.id = s.id) ORDER BY s.id",
            Map.of("afterId", afterId), max);
    }

    /**
     * Returns IDs of rows created by an older version of the derivation logic, in
     * ascending order.
     *
     * @param afterId
     *            only IDs greater than this one are returned
     * @param max
     *            maximum number of IDs
     * @return source IDs
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getIdsOfOutdatedRows(int afterId, int max) throws DAOException {
        return getIds(
            "SELECT d.id FROM " + beanEntity + " d WHERE d.id > :afterId "
                    + "AND d.derivedVersion < :version ORDER BY d.id",
            Map.of("afterId", afterId, "version", derivation.getCurrentVersion()), max);
    }

    /**
     * Returns IDs of incomplete rows in ascending order.
     *
     * @param afterId
     *            only IDs greater than this one are returned
     * @param max
     *            maximum number of IDs
     * @return source IDs
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getIdsOfIncompleteRows(int afterId, int max) throws DAOException {
        return getIds(
            "SELECT d.id FROM " + beanEntity + " d WHERE d.id > :afterId "
                    + "AND d.derivedStatus <> :ok ORDER BY d.id",
            Map.of("afterId", afterId, "ok", DerivationStatus.OK), max);
    }

    /**
     * Counts the rows per status.
     *
     * @return number of rows for each status that occurs
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public Map<DerivationStatus, Long> countByStatus() throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Map<DerivationStatus, Long> counts = new EnumMap<>(DerivationStatus.class);
            for (Object[] row : session
                    .createQuery("SELECT d.derivedStatus, COUNT(*) FROM " + beanEntity + " d GROUP BY d.derivedStatus",
                        Object[].class)
                    .list()) {
                counts.put((DerivationStatus) row[0], (Long) row[1]);
            }
            return counts;
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Counts the source rows that have no derived row yet. 
     * 
     * <p>This is the difference of the row counts of both tables, because a derived 
     * row cannot exist without its source row: the foreign key deletes it with the source row. 
     *
     * @return number of source rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countWithoutRow() throws DAOException {
        long sourceRows = count("SELECT COUNT(*) FROM " + sourceEntity, Map.of());
        return Math.max(0, sourceRows - count());
    }

    /**
     * Counts the rows created by an older version of the derivation logic.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countOutdated() throws DAOException {
        return count("SELECT COUNT(*) FROM " + beanEntity + " d WHERE d.derivedVersion < :version",
            Map.of("version", derivation.getCurrentVersion()));
    }

    /**
     * Marks all rows as outdated, so that the background job derives them again.
     * The rows keep their data until then, so searches still work. The rows are
     * updated in chunks, each in its own short transaction.
     *
     * @return number of rows marked
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long markAllOutdated() throws DAOException {
        long marked = 0;
        try (Session session = HibernateUtil.getSession()) {
            Integer maxId = session.createQuery("SELECT MAX(d.id) FROM " + beanEntity + " d", Integer.class)
                    .getSingleResult();
            if (Objects.isNull(maxId)) {
                return 0;
            }
            for (int fromId = 0; fromId < maxId; fromId += MARK_CHUNK_SIZE) {
                lock.lock();
                try {
                    Transaction transaction = session.beginTransaction();
                    marked += session
                            .createMutationQuery("UPDATE " + beanEntity + " d SET d.derivedVersion = 0 "
                                    + "WHERE d.id > :fromId AND d.id <= :toId")
                            .setParameter("fromId", fromId).setParameter("toId", fromId + MARK_CHUNK_SIZE)
                            .executeUpdate();
                    transaction.commit();
                } finally {
                    lock.unlock();
                }
            }
            return marked;
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Returns IDs and the stored fingerprints of external data, in ascending order
     * of the IDs. Incomplete rows are left out, as they are derived again anyway. Returns
     * an empty list if the derivation has no fingerprint of external data.
     *
     * @param afterId
     *            only IDs greater than this one are returned
     * @param max
     *            maximum number of rows
     * @return pairs of ID ({@code Integer}) and fingerprint (may be {@code null})
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Object[]> getFingerprints(int afterId, int max) throws DAOException {
        String fingerprintAttribute = derivation.getFingerprintAttribute();
        if (Objects.isNull(fingerprintAttribute)) {
            return Collections.emptyList();
        }
        try (Session session = HibernateUtil.getSession()) {
            return new ArrayList<>(session
                    .createQuery("SELECT d.id, d." + fingerprintAttribute + " FROM " + beanEntity + " d "
                            + "WHERE d.id > :afterId AND d.derivedStatus = :ok ORDER BY d.id",
                        Object[].class)
                    .setParameter("afterId", afterId).setParameter("ok", DerivationStatus.OK).setMaxResults(max)
                    .list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Counts the rows.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long count() throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            return session.createQuery("SELECT COUNT(*) FROM " + beanEntity, Long.class).getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    private static long count(String hql, Map<String, Object> parameters) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            var query = session.createQuery(hql, Long.class);
            parameters.forEach(query::setParameter);
            return query.getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    private static List<Integer> getIds(String hql, Map<String, Object> parameters, int max) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            var query = session.createQuery(hql, Integer.class);
            parameters.forEach(query::setParameter);
            return new ArrayList<>(query.setMaxResults(max).list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }
}
