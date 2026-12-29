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

import java.util.Collection;
import java.util.List;

import org.hibernate.StatelessSession;
import org.kitodo.data.database.enums.DerivationType;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Derives data for one purpose, such as the fulltext search of processes, from
 * the rows of a database table, such as the processes. A derivation knows how
 * to compute its output for these sources and where to store it: in one or
 * several tables, with one or many rows per source.
 *
 * <p>
 * Everything else is done by the framework, see {@link DerivationEngine}: it
 * keeps for every source which version of the logic derived its output,
 * whether the output is complete, and whether the source has changed since,
 * and it derives the sources again when needed. Saves and removals of the
 * sources with the DAOs of Kitodo are noticed, and the derivation data is updated
 * right away: for the sources themselves, and for the data of other entities
 * declared with {@link #getDependencies()}.
 *
 * <p>
 * When the logic changes so that the stored outputs are no longer correct,
 * {@link #getCurrentVersion()} must return a higher number. The background job
 * then derives all outputs of lower versions again.
 *
 * @param <O>
 *            type of the output for one source
 */
public interface Derivation<O> {

    /**
     * Returns which derivation this is. The state of its sources is stored
     * under the ID of this type.
     *
     * @return the type of the derivation
     */
    DerivationType getType();

    /**
     * Returns the current version of the derivation logic.
     *
     * @return the version, 1 or higher
     */
    int getCurrentVersion();

    /**
     * Returns the class of the entity whose rows are the sources. The key of
     * a source is the ID of its row.
     *
     * @return the entity class, for example {@code Process.class}
     */
    Class<?> getSourceClass();

    /**
     * Returns the names of the database tables in which the outputs are
     * stored, for example to compare their size with the memory of the
     * database.
     *
     * @return the table names
     */
    List<String> getOutputTableNames();

    /**
     * Derives the outputs for the given sources, without storing them. The
     * sources are read as they are stored now, so this must be called after
     * changes to them have been committed. No lock is held meanwhile, so this
     * may take long, for example to read files from a network drive.
     *
     * <p>
     * An error that concerns only one source should be returned as a failed or
     * degraded result of that source. If a runtime exception is thrown
     * instead, the framework derives the sources one by one to find the one
     * that causes it. Keys without a source are left out.
     *
     * @param keys
     *            keys of the sources, up to a few hundred
     * @return one result per existing source
     * @throws DAOException
     *             if the sources cannot be read at all, such as when the
     *             database is not available
     * @throws InterruptedException
     *             if the thread is interrupted
     */
    List<DerivationResult<O>> derive(List<Integer> keys) throws DAOException, InterruptedException;

    /**
     * Stores the outputs of the given results, replacing what is stored for
     * their sources. The output stored for the source of a failed result must
     * be kept; if there is none yet, a placeholder may be stored.
     *
     * <p>
     * The state of the sources is written in the same transaction afterwards.
     * The transaction may be repeated, so storing the same results again must
     * give the same outcome.
     *
     * @param results
     *            results of {@link #derive(List)}
     * @param session
     *            session with the transaction to write in
     */
    void storeOutputs(List<DerivationResult<O>> results, StatelessSession session);

    /**
     * Removes the outputs stored for the given sources, if any.
     *
     * @param keys
     *            keys of the sources, up to a thousand
     * @param session
     *            session with the transaction to write in
     */
    void removeOutputs(Collection<Integer> keys, StatelessSession session);

    /**
     * Returns the data of other entities that the outputs are derived from,
     * such as the title of the project of a process. When such data is saved,
     * the affected sources are derived again, see
     * {@link DerivationDependency}. Data that is read to derive but not
     * declared here is only updated by the scheduled checks.
     *
     * @return the dependencies
     */
    default List<DerivationDependency> getDependencies() {
        return List.of();
    }

    /**
     * Returns the mapped class of an output table that has exactly one row
     * for every derived source, with the key of the source as its ID. The
     * framework compares this table with the sources it has derived, to
     * notice outputs that were lost without Kitodo, for example because a
     * backup was restored that leaves out the derivation data, and derives the
     * sources concerned again.
     *
     * @return the class, or {@code null} if there is no such table, so that
     *         there is no such check
     */
    default Class<?> getOutputClassWithRowPerSource() {
        return null;
    }

    /**
     * Finds sources whose outputs were derived from data that has changed
     * since without Kitodo noticing, such as a file that was edited on the
     * drive. The background job calls this for one chunk of sources after
     * the other, and derives the sources found again.
     *
     * @param afterKey
     *            only sources with a key greater than this one are checked
     * @param max
     *            maximum number of sources to check
     * @param threads
     *            number of threads to check with
     * @param timeoutSeconds
     *            seconds to wait for the check, before the sources not
     *            checked yet are skipped
     * @return the sources found, or {@code null} if there are no more
     *         sources to check, or if no output is derived from such data
     * @throws DAOException
     *             if the database cannot be accessed
     * @throws InterruptedException
     *             if the thread is interrupted while waiting
     */
    default ExternalChangeCheck findSourcesWithChangedExternalData(int afterKey, int max, int threads,
            int timeoutSeconds) throws DAOException, InterruptedException {
        return null;
    }

    /**
     * Sets how meta.xml files are read, if the derivation reads them. They may
     * be on a slow network drive.
     *
     * @param threads
     *            number of threads that read files in parallel
     * @param timeoutSeconds
     *            seconds to wait for the next file to be read, before the
     *            drive is considered not responding
     */
    default void setMetaXmlReadOptions(int threads, int timeoutSeconds) {
    }
}
