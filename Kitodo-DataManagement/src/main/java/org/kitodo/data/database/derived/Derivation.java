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

package org.kitodo.data.database.derived;

import java.util.List;
import java.util.Objects;

import org.kitodo.data.database.beans.DerivedBean;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Computes the rows of a table of derived data. Each row belongs to one row of
 * a source table and has the same ID. Storing the rows, finding missing and
 * outdated rows, and rebuilding them in the background is done generically by
 * {@link org.kitodo.data.database.persistence.DerivedDAO} and the background
 * job, so a new kind of derived data only needs a {@link DerivedBean} subclass,
 * a migration for its table, an implementation of this interface, and a call to
 * {@link org.kitodo.data.database.persistence.DerivedDataRegistry#registerDerivation(Derivation)}.
 *
 * <p>
 * Derived data can also depend on data outside of the database, such as files.
 * Such changes are found by a fingerprint of external data, for example a file
 * modification time: the fingerprint is stored in the row when it is derived,
 * and the background job regenerates rows whose stored fingerprint differs from
 * the current one.
 *
 * @param <T>
 *            bean class of the derived table
 */
public interface Derivation<T extends DerivedBean> {

    /**
     * Returns the bean class of the derived table.
     *
     * @return the bean class
     */
    Class<T> getBeanClass();

    /**
     * Returns the bean class of the source table. Each derived row has the ID of a
     * row of this table.
     *
     * @return the source bean class
     */
    Class<?> getSourceClass();

    /**
     * Returns the current version of the derivation logic. Rows with a lower
     * version are regenerated.
     *
     * @return the current version
     */
    int getCurrentVersion();

    /**
     * Computes the rows for the given source IDs, without storing them. IDs that do
     * not exist (any longer) are skipped. This is called with up to a few hundred
     * IDs at once, so the source data should be loaded with a few queries for all
     * of them.
     *
     * @param sourceIds
     *            IDs of the source rows
     * @return the derived rows
     * @throws DAOException
     *             if the source data cannot be read
     * @throws InterruptedException
     *             if the thread is interrupted, for example when the
     *             application is stopped; then no rows are computed, as an
     *             interruption says nothing about the source rows
     */
    List<T> derive(List<Integer> sourceIds) throws DAOException, InterruptedException;

    /**
     * Creates a failed row for a source row whose data could not be derived. It has
     * the status {@link org.kitodo.data.database.enums.DerivationStatus#FAILED} and
     * no derived data. When it is written, an existing row is only marked as failed
     * and keeps its data; the empty row is only stored if there is no row yet.
     * Failed rows are tried again by the background job.
     *
     * @param sourceId
     *            ID of the source row
     * @param error
     *            description of the error
     * @return the row
     */
    T createFailedRow(Integer sourceId, String error);

    /**
     * Describes an exception briefly, for the {@code derived_error} column of a
     * derived row.
     *
     * @param exception
     *            the exception
     * @return type and message of the exception
     */
    static String describeException(Throwable exception) {
        String message = exception.getMessage();
        return exception.getClass().getSimpleName() + (Objects.nonNull(message) ? ": " + message : "");
    }

    /**
     * Sets how external data, such as files, is read while deriving rows: with how
     * many threads in parallel, and how many seconds to wait for the next result
     * before the reading is given up and the remaining rows are returned as
     * failed. Derivations that read no external data ignore this.
     *
     * @param threads
     *            number of threads
     * @param timeoutSeconds
     *            seconds to wait for the next result
     */
    default void setIngestOptions(int threads, int timeoutSeconds) {
    }

    /**
     * Returns the data of other entities that the derivation reads, so that their
     * changes update the derived rows. Changes of the source rows themselves
     * always update their derived rows, and need not be declared. Data read from
     * outside of the database is covered by the fingerprint, see
     * {@link #getFingerprintAttribute()}.
     *
     * @return the dependencies, may be empty
     */
    default List<DerivationDependency> getDependencies() {
        return List.of();
    }

    /**
     * Returns the name of the bean attribute that holds the fingerprint of external
     * data, or {@code null} if the derived data depends only on the database.
     *
     * @return attribute name, or {@code null}
     */
    default String getFingerprintAttribute() {
        return null;
    }

    /**
     * Returns the current fingerprint of external data for a source row. Only
     * called if {@link #getFingerprintAttribute()} is not {@code null}. This may
     * access the file system or a network drive, and is called by several threads
     * in parallel.
     *
     * @param sourceId
     *            ID of the source row
     * @return the current fingerprint, may be {@code null}
     */
    default Object readCurrentFingerprint(Integer sourceId) {
        return null;
    }

    /**
     * Returns a name of the derivation for log messages and for the derived
     * data tab of the system page.
     *
     * @return the name
     */
    default String getName() {
        return getBeanClass().getSimpleName();
    }
}
