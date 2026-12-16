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

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Consumer;

import jakarta.persistence.PersistenceException;

import org.apache.commons.collections4.ListUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hibernate.Session;
import org.hibernate.StatelessSession;
import org.hibernate.Transaction;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.LockAcquisitionException;
import org.hibernate.query.MutationQuery;
import org.hibernate.query.Query;
import org.kitodo.data.database.beans.DerivationState;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.HibernateUtil;
import org.kitodo.data.database.persistence.InnoDbStatus;

/**
 * Derives and stores the data of one {@link Derivation}, and keeps track of
 * the state of its sources in the table {@code derivation_state}, see
 * {@link DerivationState}. Everything specific comes from the derivation:
 * which rows are the sources, how to compute the outputs and in which tables
 * to store them.
 *
 * <p>
 * An output computed from old data must not be written after an output
 * computed from new data: for example, the background job reads a process, a
 * user saves a change and its output is written, and then the background job
 * writes its output with the old data. Therefore, the writes of each
 * derivation are ordered by a {@link DerivationWriteOrder}: the sources are
 * read and the outputs are computed without a lock, and only writing takes a
 * short lock per derivation, under which the results superseded by a later
 * read, a mark as stale or a removal are dropped. So a save never waits for
 * the background job to read files, only for it to write. It only works
 * within one Kitodo instance, which is the only supported setup.
 *
 * <p>
 * Outputs and states are written in one transaction. If something outside of
 * Kitodo writes the same rows at the same time anyway, the database may roll
 * back the transaction (on MariaDB with a deadlock, elsewhere with a duplicate
 * key); then the transaction is repeated, up to {@value #WRITE_ATTEMPTS} times
 * in all.
 *
 * @param <O>
 *            type of the output of the derivation for one source
 */
public class DerivationEngine<O> {
    private static final Logger logger = LogManager.getLogger(DerivationEngine.class);

    /**
     * Maximum number of sources derived and written at once.
     */
    private static final int LOAD_CHUNK_SIZE = 500;

    /**
     * Number of sources whose outputs and states are removed in one
     * transaction.
     */
    private static final int REMOVE_CHUNK_SIZE = 1000;

    /**
     * Range of keys marked as stale in one transaction, when all sources are
     * marked.
     */
    private static final int MARK_RANGE_SIZE = 10_000;

    /**
     * Number of given keys marked as stale in one transaction.
     */
    private static final int MARK_KEYS_CHUNK_SIZE = 1000;

    /**
     * Number of attempts to write, if something else writes the same rows at
     * the same time.
     */
    private static final int WRITE_ATTEMPTS = 3;

    private static final String STATE = DerivationState.class.getSimpleName();

    /**
     * Start of the queries for the keys of states of the derivation.
     */
    private static final String KEYS_AFTER = "SELECT s.sourceId FROM " + STATE
            + " s WHERE s.derivationType = :derivationType AND s.sourceId > :afterKey ";

    private static final String COUNT = "SELECT COUNT(*) FROM " + STATE + " s WHERE s.derivationType = :derivationType ";

    /**
     * Start of the queries for states of the derivation.
     */
    private static final String STATES = "SELECT s FROM " + STATE + " s WHERE s.derivationType = :derivationType ";

    private final Derivation<O> derivation;
    private final Consumer<DerivationEngine<?>> changeListener;
    private final DerivationWriteOrder writeOrder = new DerivationWriteOrder();

    /**
     * Creates the engine of a derivation.
     *
     * @param derivation
     *            the derivation
     * @param changeListener
     *            called with this engine after outputs or states have changed
     */
    public DerivationEngine(Derivation<O> derivation, Consumer<DerivationEngine<?>> changeListener) {
        this.derivation = derivation;
        this.changeListener = changeListener;
    }

    /**
     * Returns the derivation of this engine.
     *
     * @return the derivation
     */
    public Derivation<O> getDerivation() {
        return derivation;
    }

    /**
     * Returns the name of the derivation.
     *
     * @return the name
     */
    public String getName() {
        return derivation.getType().getName();
    }

    private int getTypeId() {
        return derivation.getType().getId();
    }

    /**
     * Derives the outputs for the given sources and stores them. The sources
     * are read as stored, so this must be called after changes to them have
     * been committed. For each chunk of keys, the outputs are computed by the
     * derivation and then written in one short transaction.
     *
     * @param keys
     *            keys of the sources
     * @throws DAOException
     *             if sources, outputs or states cannot be read or written
     * @throws InterruptedException
     *             if the thread is interrupted; the outputs of the chunk in
     *             progress are not written
     */
    public void derive(Collection<Integer> keys) throws DAOException, InterruptedException {
        deriveAndStore(keys, Level.WARN);
    }

    /**
     * Derives sources with incomplete data again, and stores the outputs. Like
     * {@link #derive(Collection)}, but sources that fail again are only logged
     * at debug level, as they were already reported.
     *
     * @param keys
     *            keys of the sources
     * @throws DAOException
     *             if sources, outputs or states cannot be read or written
     * @throws InterruptedException
     *             if the thread is interrupted; the outputs of the chunk in
     *             progress are not written
     */
    public void deriveIncompleteAgain(Collection<Integer> keys) throws DAOException, InterruptedException {
        deriveAndStore(keys, Level.DEBUG);
    }

    /**
     * Derives and stores the outputs for the given sources in chunks, and logs
     * the sources that failed at the given log level.
     */
    private void deriveAndStore(Collection<Integer> keys, Level failureLevel)
            throws DAOException, InterruptedException {
        for (List<Integer> chunk : ListUtils.partition(distinctKeys(keys), LOAD_CHUNK_SIZE)) {
            List<DerivationResult<O>> written;
            long readSequence = writeOrder.startRead();
            try {
                written = writeUnlessSuperseded(computeIsolated(chunk), readSequence);
            } finally {
                writeOrder.finishRead(readSequence);
            }
            for (DerivationResult<O> result : written) {
                if (result.isFailed()) {
                    logger.log(failureLevel, "Could not derive {} data for key {}: {}", getName(), result.getKey(),
                        result.getError());
                }
            }
            logger.debug("Derived {} data of {} sources", getName(), written.size());
        }
    }

    /**
     * Writes the results computed from the read with the given sequence
     * number, except those superseded since, see {@link DerivationWriteOrder}.
     * A superseded result has already been written from newer data, or its
     * source is left stale or removed, so dropping it loses nothing.
     *
     * @return the results written
     */
    private List<DerivationResult<O>> writeUnlessSuperseded(List<DerivationResult<O>> results, long readSequence)
            throws DAOException {
        List<DerivationResult<O>> current;
        writeOrder.lock();
        try {
            current = results.stream().filter(result -> !writeOrder.isSuperseded(result.getKey(), readSequence))
                    .toList();
            if (current.size() < results.size()) {
                logger.debug("Dropped {} of {} results of {} data, as their sources were changed while being derived",
                    results.size() - current.size(), results.size(), getName());
            }
            if (!current.isEmpty()) {
                current = storeIsolated(current);
            }
            for (DerivationResult<O> result : current) {
                writeOrder.recordWrite(result.getKey(), readSequence);
            }
        } finally {
            writeOrder.unlock();
        }
        if (!current.isEmpty()) {
            changeListener.accept(this);
        }
        return current;
    }

    /**
     * Stores results in one transaction. If that fails, they are stored one by
     * one, each in its own transaction, so that a source whose result cannot
     * be stored, for example because its output is too large for the
     * database, does not keep the other sources of its chunk from being
     * stored. Such a source is stored as failed, with the error of the storage,
     * and keeps the output of its last successful derivation.
     *
     * @return the results as stored, meaning the provided results, with a failed 
     *         result in place of each one that could not be stored
     * @throws DAOException
     *             if a source cannot even be stored as failed. Then the storage
     *             does not work at all, and nothing more is tried.
     */
    private List<DerivationResult<O>> storeIsolated(List<DerivationResult<O>> results) throws DAOException {
        try {
            storeInOneTransaction(results);
            return results;
        } catch (DAOException | RuntimeException chunkFailure) {
            logger.debug("Storing {} data of {} sources failed, storing them one by one", getName(), results.size(),
                chunkFailure);
        }
        List<DerivationResult<O>> stored = new ArrayList<>(results.size());
        for (DerivationResult<O> result : results) {
            try {
                storeInOneTransaction(List.of(result));
                stored.add(result);
            } catch (DAOException | RuntimeException e) {
                if (result.isFailed()) {
                    throw e;
                }
                Throwable cause = e instanceof DAOException && Objects.nonNull(e.getCause()) ? e.getCause() : e;
                DerivationResult<O> failed = DerivationResult.failed(result.getKey(),
                    "cannot store derivation data: " + DerivationResult.describeException(cause));
                storeInOneTransaction(List.of(failed));
                stored.add(failed);
            }
        }
        return stored;
    }

    /**
     * Stores the outputs and states of results in one transaction.
     */
    private void storeInOneTransaction(List<DerivationResult<O>> results) throws DAOException {
        writeInTransaction(session -> {
            derivation.storeOutputs(results, session);
            for (DerivationResult<O> result : results) {
                if (!result.isFailed() || markFailed(session, result) == 0) {
                    session.upsert(new DerivationState(getTypeId(), derivation.getCurrentVersion(), result));
                }
            }
        });
    }

    /**
     * Writes results that were not computed from a read, unless superseded by
     * a write in progress meanwhile.
     */
    private void writeNow(List<DerivationResult<O>> results) throws DAOException {
        long readSequence = writeOrder.startRead();
        try {
            writeUnlessSuperseded(results, readSequence);
        } finally {
            writeOrder.finishRead(readSequence);
        }
    }

    /**
     * Computes the results for a chunk of keys. If the derivation fails for
     * the chunk with an unexpected error, the sources are derived one by one,
     * so that only the sources that cause the error are stored as failed.
     * Errors of reading the sources from the storage are not isolated, as
     * they are not caused by a source, and neither is an interruption. Errors
     * of storing the results are isolated when they are stored, see
     * {@link #storeIsolated(List)}.
     */
    private List<DerivationResult<O>> computeIsolated(List<Integer> chunk)
            throws DAOException, InterruptedException {
        try {
            return derivation.derive(chunk);
        } catch (RuntimeException chunkFailure) {
            logger.debug("Deriving {} data of {} sources failed, deriving them one by one", getName(), chunk.size(),
                chunkFailure);
            List<DerivationResult<O>> results = new ArrayList<>(chunk.size());
            for (Integer key : chunk) {
                try {
                    results.addAll(derivation.derive(List.of(key)));
                } catch (RuntimeException e) {
                    results.add(DerivationResult.failed(key, DerivationResult.describeException(e)));
                }
            }
            return results;
        }
    }

    /**
     * Derives the outputs for the given sources and stores them, but never
     * fails. This is used after saving: the source has been saved, so the save
     * must not be reported as failed. If deriving fails, the error is logged
     * and the sources are marked as failed, so that the background job derives
     * them again. If the thread is interrupted, the sources are only marked as
     * stale, as they have not failed, and the interruption is kept for the
     * caller.
     *
     * @param keys
     *            keys of the sources
     */
    public void deriveAfterSave(Collection<Integer> keys) {
        try {
            derive(keys);
        } catch (InterruptedException e) {
            logger.info("Deriving {} data for keys {} was interrupted, the background job derives them", getName(),
                keys);
            // marked before the interruption is restored, so that the storage is not accessed by an
            // interrupted thread
            try {
                markStale(keys);
            } catch (DAOException | RuntimeException markException) {
                logger.error("Could not mark {} data for keys {} as stale", getName(), keys, markException);
            } finally {
                Thread.currentThread().interrupt();
            }
        } catch (DAOException | RuntimeException e) {
            logger.error("Could not derive {} data for keys {}", getName(), keys, e);
            String error = DerivationResult.describeException(e);
            Map<Integer, String> errors = new LinkedHashMap<>();
            distinctKeys(keys).forEach(key -> errors.put(key, error));
            try {
                markFailed(errors);
            } catch (DAOException | RuntimeException markException) {
                logger.error("Could not mark {} data for keys {} as failed", getName(), keys, markException);
            }
        }
    }

    /**
     * Marks sources as failed, keeping the outputs of their last successful
     * derivation. Failed sources are tried again by the background job.
     *
     * @param errors
     *            description of the error for each key
     * @throws DAOException
     *             if outputs or states cannot be written
     */
    public void markFailed(Map<Integer, String> errors) throws DAOException {
        List<DerivationResult<O>> results = new ArrayList<>(errors.size());
        errors.forEach((key, error) -> results.add(DerivationResult.failed(key, error)));
        writeNow(results);
    }

    /**
     * Stores a result as it is, without computing it. This is for tests, and
     * for results computed elsewhere.
     *
     * @param result
     *            the result
     * @throws DAOException
     *             if outputs or states cannot be written
     */
    public void storeResult(DerivationResult<O> result) throws DAOException {
        writeNow(List.of(result));
    }

    /**
     * Removes the outputs and states of the given sources.
     *
     * @param keys
     *            keys of the sources
     * @throws DAOException
     *             if outputs or states cannot be written
     */
    public void removeDerivationData(Collection<Integer> keys) throws DAOException {
        List<Integer> distinct = distinctKeys(keys);
        if (distinct.isEmpty()) {
            return;
        }
        writeOrder.lock();
        try {
            for (List<Integer> chunk : ListUtils.partition(distinct, REMOVE_CHUNK_SIZE)) {
                writeInTransaction(session -> {
                    derivation.removeOutputs(chunk, session);
                    session.createMutationQuery(
                        "DELETE FROM " + STATE + " s WHERE s.derivationType = :derivationType AND s.sourceId IN (:keys)")
                            .setParameter("derivationType", getTypeId()).setParameter("keys", chunk).executeUpdate();
                });
                // results being derived from before the removal must not be stored again
                long removeSequence = writeOrder.nextSequence();
                chunk.forEach(key -> writeOrder.recordWrite(key, removeSequence));
            }
        } finally {
            writeOrder.unlock();
        }
        changeListener.accept(this);
    }

    /**
     * Marks sources as stale, so that the background job derives them again.
     * Their outputs are kept until then. Sources without state are ignored;
     * the background job derives them anyway.
     *
     * <p>
     * The sources are marked under the write lock of the derivation, after
     * their change has been committed. So a result derived at the same time
     * from the old data is either written before and then marked, or dropped
     * when it is written after the mark, see {@link DerivationWriteOrder}.
     * This also holds for sources without state.
     *
     * @param keys
     *            keys of the sources
     * @return number of sources marked
     * @throws DAOException
     *             if the states cannot be written
     */
    public long markStale(Collection<Integer> keys) throws DAOException {
        List<Integer> distinct = distinctKeys(keys);
        long marked = 0;
        for (List<Integer> chunk : ListUtils.partition(distinct, MARK_KEYS_CHUNK_SIZE)) {
            writeOrder.lock();
            try {
                marked += updateStale("s.sourceId IN (:keys)", Map.of("keys", chunk));
                long markSequence = writeOrder.nextSequence();
                chunk.forEach(key -> writeOrder.recordWrite(key, markSequence));
            } finally {
                writeOrder.unlock();
            }
        }
        if (!distinct.isEmpty()) {
            // also if no source was marked: then new sources are waiting to be derived
            changeListener.accept(this);
        }
        return marked;
    }

    /**
     * Marks all sources as stale, so that the background job derives all of
     * them again. Their outputs are kept until then. The states are updated
     * in chunks, each in its own short transaction.
     *
     * @return number of sources marked
     * @throws DAOException
     *             if the states cannot be read or written
     */
    public long markAllStale() throws DAOException {
        Integer highestKey;
        try (Session session = HibernateUtil.getSession()) {
            highestKey = session.createQuery(
                "SELECT MAX(s.sourceId) FROM " + STATE + " s WHERE s.derivationType = :derivationType", Integer.class)
                    .setParameter("derivationType", getTypeId()).getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
        if (Objects.isNull(highestKey)) {
            return 0;
        }
        // results being derived from before must not overwrite the marks
        writeOrder.lock();
        try {
            writeOrder.raiseFloor(writeOrder.nextSequence());
        } finally {
            writeOrder.unlock();
        }
        long marked = 0;
        for (int afterKey = 0; afterKey < highestKey; afterKey += MARK_RANGE_SIZE) {
            writeOrder.lock();
            try {
                marked += updateStale("s.sourceId > :afterKey AND s.sourceId <= :upToKey",
                    Map.of("afterKey", afterKey, "upToKey", afterKey + MARK_RANGE_SIZE));
            } finally {
                writeOrder.unlock();
            }
        }
        changeListener.accept(this);
        return marked;
    }


    /**
     * Cleans up the FULLTEXT indexes of the output tables by rebuilding the
     * tables, see {@link InnoDbStatus#optimizeTable(String)}. To be called
     * before or after most outputs are written again, as each changed row
     * leaves its old entries behind in the index. Searches keep working
     * meanwhile; writes of outputs, and so saves of the sources, wait until
     * the end.
     *
     * @return whether a table was rebuilt; {@code false} if no output table
     *         has a FULLTEXT index, or if the database is not MariaDB or MySQL
     * @throws DAOException
     *             if the database cannot be accessed, or reports an error
     */
    public boolean optimizeOutputs() throws DAOException {
        boolean optimized = false;
        writeOrder.lock();
        try {
            for (String tableName : derivation.getOutputTableNames()) {
                if (InnoDbStatus.hasFulltextIndex(tableName)) {
                    InnoDbStatus.optimizeTable(tableName);
                    optimized = true;
                }
            }
        } catch (PersistenceException e) {
            throw new DAOException(e);
        } finally {
            writeOrder.unlock();
        }
        return optimized;
    }

    /**
     * Returns keys of sources that have not been derived yet, in ascending
     * order.
     *
     * @param afterKey
     *            only keys greater than this one are returned
     * @param max
     *            maximum number of keys
     * @return the keys
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getMissingKeys(int afterKey, int max) throws DAOException {
        return getKeys("SELECT x.id FROM " + getSourceName() + " x WHERE x.id > :afterKey AND NOT EXISTS (SELECT 1 FROM "
                + STATE + " s WHERE s.derivationType = :derivationType AND s.sourceId = x.id) ORDER BY x.id",
            afterKey, Map.of(), max);
    }

    /**
     * Returns keys of states whose source no longer exists, in ascending
     * order, for example because it was deleted without Kitodo.
     *
     * @param afterKey
     *            only keys greater than this one are returned
     * @param max
     *            maximum number of keys
     * @return the keys
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getOrphanedKeys(int afterKey, int max) throws DAOException {
        return getKeys(KEYS_AFTER + "AND NOT EXISTS (SELECT 1 FROM " + getSourceName()
                + " x WHERE x.id = s.sourceId) ORDER BY s.sourceId",
            afterKey, Map.of(), max);
    }

    /**
     * Returns whether outputs seem to be lost: the output table has fewer
     * rows than sources have been derived, for example because a backup was
     * restored that leaves out the derivation data. To be called when orphaned
     * data has been removed, as the numbers differ before, too.
     *
     * @return whether outputs are missing; {@code false} if the derivation
     *         has no table to compare with, see
     *         {@link Derivation#getOutputClassWithRowPerSource()}
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public boolean hasLostOutputs() throws DAOException {
        return countSourcesWithOutput() < countDerived();
    }

    /**
     * Returns keys of sources that have been derived, but whose output is no
     * longer stored, in ascending order. Only to be called if
     * {@link #hasLostOutputs()}.
     *
     * @param afterKey
     *            only keys greater than this one are returned
     * @param max
     *            maximum number of keys
     * @return the keys
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getKeysWithLostOutput(int afterKey, int max) throws DAOException {
        return getKeys(KEYS_AFTER + "AND NOT EXISTS (SELECT 1 FROM "
                + derivation.getOutputClassWithRowPerSource().getSimpleName()
                + " o WHERE o.id = s.sourceId) ORDER BY s.sourceId",
            afterKey, Map.of(), max);
    }

    /**
     * Returns keys of sources derived by an older version of the derivation
     * logic, in ascending order.
     *
     * @param afterKey
     *            only keys greater than this one are returned
     * @param max
     *            maximum number of keys
     * @return the keys
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getOutdatedKeys(int afterKey, int max) throws DAOException {
        return getKeys(KEYS_AFTER + "AND s.version < :version ORDER BY s.sourceId", afterKey,
            Map.of("version", derivation.getCurrentVersion()), max);
    }

    /**
     * Returns keys of sources that have changed since they were derived, in
     * ascending order. See {@link #markStale(Collection)}.
     *
     * @param afterKey
     *            only keys greater than this one are returned
     * @param max
     *            maximum number of keys
     * @return the keys
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getStaleKeys(int afterKey, int max) throws DAOException {
        return getKeys(KEYS_AFTER + "AND s.stale = :stale ORDER BY s.sourceId", afterKey, Map.of("stale", true), max);
    }

    /**
     * Returns keys of sources whose derivation data is failed or degraded, in
     * ascending order.
     *
     * @param afterKey
     *            only keys greater than this one are returned
     * @param max
     *            maximum number of keys
     * @return the keys
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<Integer> getIncompleteKeys(int afterKey, int max) throws DAOException {
        return getKeys(KEYS_AFTER + "AND s.status <> :ok ORDER BY s.sourceId", afterKey,
            Map.of("ok", DerivationStatus.OK), max);
    }

    /**
     * Returns the state of a source.
     *
     * @param key
     *            key of the source
     * @return the state, or {@code null} if the source has not been derived
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public DerivationState getState(Integer key) throws DAOException {
        List<DerivationState> states = getStates("AND s.sourceId = :key", Map.of("key", key), 1);
        return states.isEmpty() ? null : states.get(0);
    }

    /**
     * Returns the states of the derivation that meet an HQL condition on the
     * alias {@code s}.
     */
    private List<DerivationState> getStates(String condition, Map<String, Object> parameters, int max)
            throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Query<DerivationState> query = session.createQuery(STATES + condition, DerivationState.class);
            query.setParameter("derivationType", getTypeId());
            parameters.forEach(query::setParameter);
            return new ArrayList<>(query.setMaxResults(max).list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Returns a page of the sources whose derivation data has problems (errors
     * or warnings), in ascending order of the keys, to show them to
     * administrators.
     *
     * @param first
     *            number of such sources to skip
     * @param max
     *            maximum number of sources
     * @return the states of these sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public List<DerivationState> getProblems(int first, int max) throws DAOException {
        // two queries, not one with OR, so that each uses its index: with OR, the database may
        // scan the table in the order of the keys until it has found a page of rows. Any row of
        // the page is among the first rows of one of the queries, up to the end of the page.
        SortedSet<Integer> keys = new TreeSet<>(getIncompleteKeys(0, first + max));
        keys.addAll(getKeys(KEYS_AFTER + "AND s.warning IS NOT NULL ORDER BY s.sourceId", 0, Map.of(), first + max));
        List<Integer> page = keys.stream().skip(first).limit(max).toList();
        if (page.isEmpty()) {
            return new ArrayList<>();
        }
        return getStates("AND s.sourceId IN (:keys) ORDER BY s.sourceId", Map.of("keys", page), max);
    }

    /**
     * Counts the existing sources, for example all processes.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countSources() throws DAOException {
        return countRows(derivation.getSourceClass());
    }

    /**
     * Counts the sources that have been derived, including those that failed.
     *
     * @return number of sources with state
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countDerived() throws DAOException {
        return count(COUNT, Map.of());
    }

    /**
     * Counts the sources that have not been derived yet. This is the
     * difference of the numbers of sources and states, so it is too low while
     * there are states of sources that no longer exist.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countMissing() throws DAOException {
        return Math.max(0, countSources() - countDerived());
    }

    /**
     * Counts the sources without usable derivation data: those that have not
     * been derived yet, and those whose output was lost, as far as the
     * derivation can tell, see
     * {@link Derivation#getOutputClassWithRowPerSource()}.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countSourcesWithoutOutput() throws DAOException {
        return Math.max(0, countSources() - Math.min(countDerived(), countSourcesWithOutput()));
    }

    /**
     * Counts the rows of the output table that has a row per derived source;
     * if there is none, this is the highest number, so that no output counts
     * as lost.
     */
    private long countSourcesWithOutput() throws DAOException {
        Class<?> outputClass = derivation.getOutputClassWithRowPerSource();
        return Objects.nonNull(outputClass) ? countRows(outputClass) : Long.MAX_VALUE;
    }

    /**
     * Counts the derived sources per status.
     *
     * @return number of sources for each status that occurs
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public Map<DerivationStatus, Long> countByStatus() throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Map<DerivationStatus, Long> counts = new EnumMap<>(DerivationStatus.class);
            for (Object[] row : session
                    .createQuery("SELECT s.status, COUNT(*) FROM " + STATE
                            + " s WHERE s.derivationType = :derivationType GROUP BY s.status", Object[].class)
                    .setParameter("derivationType", getTypeId()).list()) {
                counts.put((DerivationStatus) row[0], (Long) row[1]);
            }
            return counts;
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Counts the sources whose derivation data is failed or degraded.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countIncomplete() throws DAOException {
        Map<DerivationStatus, Long> counts = countByStatus();
        return counts.getOrDefault(DerivationStatus.FAILED, 0L) + counts.getOrDefault(DerivationStatus.DEGRADED, 0L);
    }

    /**
     * Counts the sources whose derivation data is complete, but has warnings.
     * Together with {@link #countIncomplete()}, this is the number of sources
     * returned by {@link #getProblems(int, int)}.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countCompleteWithWarnings() throws DAOException {
        return count(COUNT + "AND s.status = :ok AND s.warning IS NOT NULL", Map.of("ok", DerivationStatus.OK));
    }

    /**
     * Counts the sources derived by an older version of the derivation logic.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countOutdated() throws DAOException {
        return count(COUNT + "AND s.version < :version", Map.of("version", derivation.getCurrentVersion()));
    }

    /**
     * Counts the sources that have changed since they were derived.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countStale() throws DAOException {
        return count(COUNT + "AND s.stale = :stale", Map.of("stale", true));
    }

    /**
     * Counts the sources that are outdated or stale, each only once, for
     * example to show how many are up to date.
     *
     * @return number of sources
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public long countOutdatedOrStale() throws DAOException {
        return count(COUNT + "AND (s.version < :version OR s.stale = :stale)",
            Map.of("version", derivation.getCurrentVersion(), "stale", true));
    }

    /**
     * Writes outputs and states in one transaction, which is repeated if the
     * database rolls it back because of concurrent writes.
     */
    private static void writeInTransaction(Consumer<StatelessSession> write) throws DAOException {
        for (int attempt = 1;; attempt++) {
            try (StatelessSession session = HibernateUtil.openStatelessSession()) {
                Transaction transaction = session.beginTransaction();
                try {
                    write.accept(session);
                    transaction.commit();
                    return;
                } catch (RuntimeException e) {
                    if (transaction.isActive()) {
                        transaction.rollback();
                    }
                    throw e;
                }
            } catch (LockAcquisitionException | ConstraintViolationException e) {
                if (attempt >= WRITE_ATTEMPTS) {
                    throw new DAOException(e);
                }
            } catch (PersistenceException e) {
                throw new DAOException(e);
            }
        }
    }

    /**
     * Marks the state of a source as failed, keeping the rest of it, and
     * returns the number of states changed: 0 if the source has no state. The
     * source is no longer stale: failed sources are tried again by every full
     * check, but not by every run for stale sources.
     */
    private int markFailed(StatelessSession session, DerivationResult<?> result) {
        return session
                .createMutationQuery("UPDATE " + STATE + " s SET s.status = :failed, s.error = :error, "
                        + "s.stale = :stale WHERE s.derivationType = :derivationType AND s.sourceId = :key")
                .setParameter("failed", DerivationStatus.FAILED).setParameter("error", result.getError())
                .setParameter("stale", false).setParameter("derivationType", getTypeId())
                .setParameter("key", result.getKey()).executeUpdate();
    }

    /**
     * Marks the states that meet an HQL condition on the alias {@code s} as
     * stale, in a transaction of its own.
     */
    private int updateStale(String condition, Map<String, Object> parameters) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Transaction transaction = session.beginTransaction();
            MutationQuery update = session.createMutationQuery(
                "UPDATE " + STATE + " s SET s.stale = :stale WHERE s.derivationType = :derivationType AND " + condition);
            update.setParameter("stale", true).setParameter("derivationType", getTypeId());
            parameters.forEach(update::setParameter);
            int updated = update.executeUpdate();
            transaction.commit();
            return updated;
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Runs an HQL query for keys, with the parameters {@code derivationType} and
     * {@code afterKey} and the given ones, returning at most the given number
     * of keys.
     */
    private List<Integer> getKeys(String hql, int afterKey, Map<String, Object> parameters, int max)
            throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Query<Integer> query = session.createQuery(hql, Integer.class);
            query.setParameter("derivationType", getTypeId()).setParameter("afterKey", afterKey);
            parameters.forEach(query::setParameter);
            return new ArrayList<>(query.setMaxResults(max).list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    /**
     * Runs an HQL query that counts states, with the parameter
     * {@code derivationType} and the given ones.
     */
    private long count(String hql, Map<String, Object> parameters) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Query<Long> query = session.createQuery(hql, Long.class);
            query.setParameter("derivationType", getTypeId());
            parameters.forEach(query::setParameter);
            return query.getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    private static long countRows(Class<?> entityClass) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            // name of a mapped class, not user input
            return session.createQuery("SELECT COUNT(*) FROM " + entityClass.getSimpleName(), Long.class)
                    .getSingleResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    private String getSourceName() {
        return derivation.getSourceClass().getSimpleName();
    }

    private static List<Integer> distinctKeys(Collection<Integer> keys) {
        return keys.stream().filter(Objects::nonNull).distinct().toList();
    }
}
