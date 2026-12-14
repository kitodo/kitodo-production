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
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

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
import org.kitodo.data.database.derived.DerivedProblemRow;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Reads and writes a table of derived data. Everything specific to the table
 * comes from its {@link Derivation}: which bean, which source table, how to
 * compute the rows, and whether there is a fingerprint of external data.
 *
 * <p> A row computed from old data must not be written after a row computed
 * from new data: for example, the background job ({@code DerivedTableJob} in
 * the main application) reads a process, a user saves a change and its row is
 * written, and then the background job writes its row with the old data.
 * Therefore, the writes of each derived table are ordered by a
 * {@link DerivedWriteOrder}: the source data is read and the rows are computed
 * without a lock, and only writing takes a short lock per table, under which
 * the rows superseded by a later read, a mark as stale or a removal are
 * dropped. So a save never waits for the background job to read meta.xml
 * files, only for it to write. It only works within one Kitodo instance, which
 * is the only supported setup.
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
     * Range of IDs marked as stale in one statement, when all rows are marked.
     */
    private static final int MARK_CHUNK_SIZE = 10_000;

    /**
     * Number of given IDs marked as stale in one statement.
     */
    private static final int MARK_IDS_CHUNK_SIZE = 1000;

    /**
     * One write order per derived table, shared by all DAOs of the table.
     */
    private static final Map<Class<?>, DerivedWriteOrder> WRITE_ORDERS = new ConcurrentHashMap<>();

    private final Derivation<T> derivation;
    private final String derivedEntityName;
    private final String sourceEntityName;
    private final DerivedWriteOrder writeOrder;

    /**
     * Creates a DAO for the table of a derivation.
     *
     * @param derivation
     *            the derivation
     */
    public DerivedDAO(Derivation<T> derivation) {
        this.derivation = derivation;
        // entity names of the mapped classes, used in HQL; not user input
        this.derivedEntityName = derivation.getBeanClass().getSimpleName();
        this.sourceEntityName = derivation.getSourceClass().getSimpleName();
        this.writeOrder = WRITE_ORDERS.computeIfAbsent(derivation.getBeanClass(),
            beanClass -> new DerivedWriteOrder());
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
     * @throws InterruptedException
     *             if the thread is interrupted; the rows of the chunk in
     *             progress are not written
     */
    public void derive(Collection<Integer> sourceIds) throws DAOException, InterruptedException {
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
     * @throws InterruptedException
     *             if the thread is interrupted; the rows of the chunk in
     *             progress are not written
     */
    public void deriveIncompleteAgain(Collection<Integer> sourceIds) throws DAOException, InterruptedException {
        deriveAndStore(sourceIds, Level.DEBUG);
    }

    /**
     * Derives and stores the rows for the given source IDs in chunks, and logs
     * the rows that failed at the given log level.
     */
    private void deriveAndStore(Collection<Integer> sourceIds, Level failureLevel)
            throws DAOException, InterruptedException {
        List<Integer> ids = sourceIds.stream().filter(Objects::nonNull).distinct().toList();
        for (List<Integer> chunk : ListUtils.partition(ids, LOAD_CHUNK_SIZE)) {
            List<T> rows;
            long readSequence = writeOrder.startRead();
            try {
                rows = writeUnlessSuperseded(computeIsolated(chunk), readSequence);
            } finally {
                writeOrder.finishRead(readSequence);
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
     * Writes the rows computed from the read with the given sequence number,
     * except those superseded since, see {@link DerivedWriteOrder}. A
     * superseded row has already been written from newer data, or is left
     * stale or removed, so dropping it loses nothing.
     *
     * @return the rows written
     */
    private List<T> writeUnlessSuperseded(List<T> rows, long readSequence) throws DAOException {
        List<T> current;
        writeOrder.lock();
        try {
            current = rows.stream().filter(row -> !writeOrder.isSuperseded(row.getId(), readSequence))
                    .toList();
            if (current.size() < rows.size()) {
                logger.debug("Dropped {} of {} rows of {} data, as they were changed while being derived",
                    rows.size() - current.size(), rows.size(), derivation.getName());
            }
            writeWithRetry(current);
            for (T row : current) {
                writeOrder.recordWrite(row.getId(), readSequence);
            }
        } finally {
            writeOrder.unlock();
        }
        if (!current.isEmpty()) {
            DerivedDataRegistry.notifyRowsChanged(this);
        }
        return current;
    }

    /**
     * Writes rows that were not computed from a read, unless superseded by a
     * write in progress meanwhile.
     */
    private void writeNow(List<T> rows) throws DAOException {
        long readSequence = writeOrder.startRead();
        try {
            writeUnlessSuperseded(rows, readSequence);
        } finally {
            writeOrder.finishRead(readSequence);
        }
    }

    /**
     * Computes the derived rows for a chunk of source IDs. If the derivation
     * fails for the chunk with an unexpected error, the rows are computed one
     * by one, so that only the rows that cause the error are stored as failed.
     * Database errors are not isolated, as they are not caused by a row, and
     * neither is an interruption.
     */
    private List<T> computeIsolated(List<Integer> chunk) throws DAOException, InterruptedException {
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
                    rows.add(derivation.createFailedRow(id, Derivation.describeException(e)));
                }
            }
            return rows;
        }
    }

    /**
     * Derives the rows for the given source IDs and stores them, but never fails.
     * This is used after saving: the source has been saved, so the save must not be
     * reported as failed. If deriving fails, the error is logged and the rows are
     * marked as failed, so that the background job derives them again. If the
     * thread is interrupted, the rows are only marked as stale, as they have not
     * failed, and the interruption is kept for the caller.
     *
     * @param sourceIds
     *            IDs of the source rows
     */
    public void deriveAfterSave(Collection<Integer> sourceIds) {
        try {
            derive(sourceIds);
        } catch (InterruptedException e) {
            logger.info("Deriving {} data for IDs {} was interrupted, the background job derives them",
                derivation.getName(), sourceIds);
            // marked before the interruption is restored, so that the database is not accessed by an
            // interrupted thread
            try {
                markStale(sourceIds);
            } catch (DAOException | RuntimeException markException) {
                logger.error("Could not mark {} data for IDs {} as stale", derivation.getName(), sourceIds,
                    markException);
            } finally {
                Thread.currentThread().interrupt();
            }
        } catch (DAOException | RuntimeException e) {
            logger.error("Could not derive {} data for IDs {}", derivation.getName(), sourceIds, e);
            String error = Derivation.describeException(e);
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
        errors.forEach((id, error) -> rows.add(derivation.createFailedRow(id, error)));
        writeNow(rows);
    }

    /**
     * Stores a derived row as it is, without computing it. This is for tests,
     * and for rows computed elsewhere.
     *
     * @param row
     *            the row
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public void save(T row) throws DAOException {
        writeNow(List.of(row));
    }

    /**
     * Writes rows in one transaction with {@link
     * StatelessSession#upsert(Object)}, which updates an existing row or
     * inserts a new one. Failed rows only mark an existing row as failed,
     * keeping its data. Within Kitodo, the write lock prevents concurrent writes of
     * the same table. If something else writes the same rows at the same time
     * anyway, the database may roll back the transaction (on MariaDB with a
     * deadlock, elsewhere with a duplicate key); then the transaction is
     * repeated, up to {@value #WRITE_ATTEMPTS} times in all.
     */
    private void writeWithRetry(List<T> rows) throws DAOException {
        if (rows.isEmpty()) {
            return;
        }
        for (int attempt = 1;; attempt++) {
            try {
                upsertInTransaction(rows);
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

    /**
     * Writes rows in one transaction: inserts or updates them, or marks existing
     * rows as failed.
     */
    private void upsertInTransaction(List<T> rows) {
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
     * failed row if there is none. The row is no longer stale: failed rows are
     * tried again by every full check, but not by every run for stale rows.
     */
    private void markFailedInSession(StatelessSession session, T failedRow) {
        int updated = session
                .createMutationQuery("UPDATE " + derivedEntityName
                        + " SET derivedStatus = :failed, derivedError = :error, derivedStale = :stale WHERE id = :id")
                .setParameter("failed", DerivationStatus.FAILED).setParameter("error", failedRow.getDerivedError())
                .setParameter("stale", false).setParameter("id", failedRow.getId()).executeUpdate();
        if (updated == 0) {
            session.upsert(failedRow);
        }
    }

    /**
     * Removes the derived rows of the given source rows.
     *
     * @param sourceIds
     *            IDs of the source rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public void removeRows(Collection<Integer> sourceIds) throws DAOException {
        List<Integer> ids = sourceIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return;
        }
        writeOrder.lock();
        try (Session session = HibernateUtil.getSession()) {
            Transaction transaction = session.beginTransaction();
            for (List<Integer> chunk : ListUtils.partition(ids, DELETE_CHUNK_SIZE)) {
                session.createMutationQuery("DELETE FROM " + derivedEntityName + " WHERE id IN (:ids)")
                        .setParameter("ids", chunk).executeUpdate();
            }
            transaction.commit();
            // rows being derived from before the removal must not create the rows again
            long removeSequence = writeOrder.nextSequence();
            ids.forEach(id -> writeOrder.recordWrite(id, removeSequence));
        } catch (PersistenceException e) {
            throw new DAOException(e);
        } finally {
            writeOrder.unlock();
        }
        DerivedDataRegistry.notifyRowsChanged(this);
    }

    /**
     * Returns the derived row of a source row.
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
     * Returns a page of rows with problems, in ascending order of the IDs, to
     * show them to administrators. Problems are errors, which make a row
     * incomplete (failed or degraded), and warnings, which complete rows may
     * also have. Only what is shown is read, not the derived data of the rows.
     *
     * @param first
     *            number of such rows to skip
     * @param max
     *            maximum number of rows
     * @return the rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<DerivedProblemRow> getRowsWithProblems(int first, int max) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            // two queries, not one with OR, so that each uses its index: with OR, the database
            // may scan the table in the order of the IDs until it has found a page of rows. Any
            // row of the page is among the first rows of one of the queries, up to the end of
            // the page, so no more IDs are read.
            int endOfPage = first + max;
            SortedSet<Integer> ids = new TreeSet<>(session
                    .createQuery("SELECT d.id FROM " + derivedEntityName
                            + " d WHERE d.derivedStatus <> :ok ORDER BY d.id", Integer.class)
                    .setParameter("ok", DerivationStatus.OK).setMaxResults(endOfPage).list());
            ids.addAll(session.createQuery("SELECT d.id FROM " + derivedEntityName
                    + " d WHERE d.derivedWarning IS NOT NULL ORDER BY d.id", Integer.class)
                    .setMaxResults(endOfPage).list());
            List<Integer> page = ids.stream().skip(first).limit(max).toList();
            if (page.isEmpty()) {
                return new ArrayList<>();
            }
            return new ArrayList<>(session
                    .createQuery("SELECT new " + DerivedProblemRow.class.getName()
                            + "(d.id, d.derivedStatus, d.derivedError, d.derivedWarning) FROM " + derivedEntityName
                            + " d WHERE d.id IN (:ids) ORDER BY d.id", DerivedProblemRow.class)
                    .setParameter("ids", page).list());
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
        return countByQuery("SELECT COUNT(*) FROM " + derivedEntityName + " d WHERE d.derivedStatus <> :ok",
            Map.of("ok", DerivationStatus.OK));
    }

    /**
     * Counts the complete rows that have warnings. Together with
     * {@link #countIncomplete()}, this is the number of rows returned by
     * {@link #getRowsWithProblems(int, int)}.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countCompleteWithWarnings() throws DAOException {
        return countByQuery("SELECT COUNT(*) FROM " + derivedEntityName
                + " d WHERE d.derivedStatus = :ok AND d.derivedWarning IS NOT NULL",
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
        return getIdsByQuery("SELECT s.id FROM " + sourceEntityName + " s WHERE s.id > :afterId AND NOT EXISTS "
                + "(SELECT 1 FROM " + derivedEntityName + " d WHERE d.id = s.id) ORDER BY s.id",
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
        return getIdsByQuery(
            "SELECT d.id FROM " + derivedEntityName + " d WHERE d.id > :afterId "
                    + "AND d.derivedVersion < :version ORDER BY d.id",
            Map.of("afterId", afterId, "version", derivation.getCurrentVersion()), max);
    }

    /**
     * Returns IDs of rows whose source data has changed since they were derived,
     * in ascending order. See {@link #markStale(Collection)}.
     *
     * @param afterId
     *            only IDs greater than this one are returned
     * @param max
     *            maximum number of IDs
     * @return source IDs
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getIdsOfStaleRows(int afterId, int max) throws DAOException {
        return getIdsByQuery("SELECT d.id FROM " + derivedEntityName + " d WHERE d.id > :afterId AND d.derivedStale = :stale "
                + "ORDER BY d.id", Map.of("afterId", afterId, "stale", true), max);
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
        return getIdsByQuery(
            "SELECT d.id FROM " + derivedEntityName + " d WHERE d.id > :afterId "
                    + "AND d.derivedStatus <> :ok ORDER BY d.id",
            Map.of("afterId", afterId, "ok", DerivationStatus.OK), max);
    }

    /**
     * Counts the derived rows per {@link DerivationStatus}.
     *
     * @return number of rows for each status that occurs
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public Map<DerivationStatus, Long> countByStatus() throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Map<DerivationStatus, Long> counts = new EnumMap<>(DerivationStatus.class);
            for (Object[] row : session
                    .createQuery("SELECT d.derivedStatus, COUNT(*) FROM " + derivedEntityName + " d GROUP BY d.derivedStatus",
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
        return Math.max(0, countSourceRows() - countRows());
    }

    /**
     * Counts the rows of the source table, for example all processes.
     *
     * @return number of source rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countSourceRows() throws DAOException {
        return countByQuery("SELECT COUNT(*) FROM " + sourceEntityName, Map.of());
    }

    /**
     * Counts the rows created by an older version of the derivation logic.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countOutdated() throws DAOException {
        return countByQuery("SELECT COUNT(*) FROM " + derivedEntityName + " d WHERE d.derivedVersion < :version",
            Map.of("version", derivation.getCurrentVersion()));
    }

    /**
     * Counts the rows that are outdated or stale, each only once, for example to
     * show how many rows are up to date.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countOutdatedOrStale() throws DAOException {
        return countByQuery("SELECT COUNT(*) FROM " + derivedEntityName + " d WHERE d.derivedVersion < :version "
                + "OR d.derivedStale = :stale", Map.of("version", derivation.getCurrentVersion(), "stale", true));
    }

    /**
     * Counts the rows whose source data has changed since they were derived.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countStale() throws DAOException {
        return countByQuery("SELECT COUNT(*) FROM " + derivedEntityName + " d WHERE d.derivedStale = :stale",
            Map.of("stale", true));
    }

    /**
     * Marks rows as stale, so that the background job derives them again. The
     * rows keep their data until then, so searches still work with it. Source IDs
     * without a row are ignored; the background job creates their rows anyway.
     *
     * <p>
     * The rows are marked under the write lock of the table, after the change of
     * the source data has been committed. So a row derived at the same time from
     * the old data is either written before and then marked, or dropped when it
     * is written after the mark, see {@link DerivedWriteOrder}. This also holds for
     * source IDs without a row.
     *
     * @param sourceIds
     *            IDs of the source rows
     * @return number of rows marked
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long markStale(Collection<Integer> sourceIds) throws DAOException {
        List<Integer> ids = sourceIds.stream().filter(Objects::nonNull).distinct().toList();
        long marked = 0;
        for (List<Integer> chunk : ListUtils.partition(ids, MARK_IDS_CHUNK_SIZE)) {
            writeOrder.lock();
            try {
                marked += updateStale("d.id IN (:ids)", Map.of("ids", chunk));
                long markSequence = writeOrder.nextSequence();
                chunk.forEach(id -> writeOrder.recordWrite(id, markSequence));
            } finally {
                writeOrder.unlock();
            }
        }
        if (!ids.isEmpty()) {
            // also if no row was marked: then new source rows are waiting for their first row
            DerivedDataRegistry.notifyRowsChanged(this);
        }
        return marked;
    }

    /**
     * Marks all rows as stale, so that the background job derives all of them
     * again. The rows keep their data until then, so searches still work. The rows
     * are updated in chunks, each in its own short transaction.
     *
     * @return number of rows marked
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long markAllStale() throws DAOException {
        Integer maxId;
        try (Session session = HibernateUtil.getSession()) {
            maxId = session.createQuery("SELECT MAX(d.id) FROM " + derivedEntityName + " d", Integer.class)
                    .getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
        if (Objects.isNull(maxId)) {
            return 0;
        }
        // rows being derived from before must not overwrite the marks
        writeOrder.lock();
        try {
            writeOrder.raiseFloor(writeOrder.nextSequence());
        } finally {
            writeOrder.unlock();
        }
        long marked = 0;
        for (int fromId = 0; fromId < maxId; fromId += MARK_CHUNK_SIZE) {
            marked += updateStale("d.id > :fromId AND d.id <= :toId",
                Map.of("fromId", fromId, "toId", fromId + MARK_CHUNK_SIZE));
        }
        DerivedDataRegistry.notifyRowsChanged(this);
        return marked;
    }

    /**
     * Cleans up the FULLTEXT index of the table, if it has one, by rebuilding
     * the table, see {@link InnoDbStatus#optimizeTable(String)}. To be called
     * after most rows were written again, as each changed row leaves its old
     * entries behind in the index. Searches keep working meanwhile; writes to the
     * table, and so saves of the source rows, wait until the end.
     *
     * @return whether the table was rebuilt; {@code false} if it has no
     *         FULLTEXT index, or if the database is not MariaDB or MySQL
     * @throws DAOException
     *             if the database cannot be accessed, or reports an error
     */
    public boolean cleanUpFulltextIndex() throws DAOException {
        String tableName = getTableName();
        if (!InnoDbStatus.hasFulltextIndex(tableName)) {
            return false;
        }
        // writers wait here, without holding a database connection
        writeOrder.lock();
        try {
            InnoDbStatus.optimizeTable(tableName);
        } finally {
            writeOrder.unlock();
        }
        return true;
    }

    /**
     * Marks the derived rows that meet an HQL condition on the alias {@code d}
     * as stale.
     */
    private int updateStale(String condition, Map<String, Object> parameters) throws DAOException {
        writeOrder.lock();
        try (Session session = HibernateUtil.getSession()) {
            Transaction transaction = session.beginTransaction();
            var update = session.createMutationQuery("UPDATE " + derivedEntityName + " d SET d.derivedStale = :stale "
                    + "WHERE " + condition);
            update.setParameter("stale", true);
            parameters.forEach(update::setParameter);
            int updated = update.executeUpdate();
            transaction.commit();
            return updated;
        } catch (PersistenceException e) {
            throw new DAOException(e);
        } finally {
            writeOrder.unlock();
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
                    .createQuery("SELECT d.id, d." + fingerprintAttribute + " FROM " + derivedEntityName + " d "
                            + "WHERE d.id > :afterId AND d.derivedStatus = :ok ORDER BY d.id",
                        Object[].class)
                    .setParameter("afterId", afterId).setParameter("ok", DerivationStatus.OK).setMaxResults(max)
                    .list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Counts the rows of the derived table.
     *
     * @return number of rows
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countRows() throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            return session.createQuery("SELECT COUNT(*) FROM " + derivedEntityName, Long.class).getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Runs an HQL query that counts rows, with the given query parameters.
     */
    private static long countByQuery(String hql, Map<String, Object> parameters) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            var query = session.createQuery(hql, Long.class);
            parameters.forEach(query::setParameter);
            return query.getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Runs an HQL query for IDs with the given query parameters, returning at
     * most the given number of IDs.
     */
    private static List<Integer> getIdsByQuery(String hql, Map<String, Object> parameters, int max)
            throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            var query = session.createQuery(hql, Integer.class);
            parameters.forEach(query::setParameter);
            return new ArrayList<>(query.setMaxResults(max).list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }
}
