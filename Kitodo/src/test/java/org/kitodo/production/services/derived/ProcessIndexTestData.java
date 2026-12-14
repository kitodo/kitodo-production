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

package org.kitodo.production.services.derived;

import java.util.List;
import java.util.Objects;

import org.hibernate.Session;
import org.kitodo.data.database.beans.DerivedProcessIndex;
import org.kitodo.data.database.derived.DerivationEngine;
import org.kitodo.data.database.derived.DerivationResult;
import org.kitodo.data.database.derived.ProcessIndexDerivation;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivedDataRegistry;
import org.kitodo.data.database.persistence.HibernateUtil;

/**
 * Reads and writes the fulltext search data of processes for tests.
 */
public final class ProcessIndexTestData {

    private ProcessIndexTestData() {
    }

    /**
     * Returns the engine of the derivation of the fulltext search data.
     *
     * @return the engine
     */
    @SuppressWarnings("unchecked")
    public static DerivationEngine<DerivedProcessIndex> getEngine() {
        return (DerivationEngine<DerivedProcessIndex>) DerivedDataRegistry.getDerivations()
                .getEngineByName(ProcessIndexDerivation.NAME);
    }

    /**
     * Stores tokens as the fulltext search data of a process, without
     * deriving them.
     *
     * @param processId
     *            ID of the process
     * @param tokens
     *            the tokens
     * @param errors
     *            errors found while deriving; if there are any, the data is
     *            degraded
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static void storeTokens(Integer processId, String tokens, List<String> errors)
            throws DAOException {
        getEngine().storeResult(DerivationResult.of(processId, new DerivedProcessIndex(processId, tokens, null), errors,
            List.of()));
    }

    /**
     * Marks the fulltext search data of a process as failed.
     *
     * @param processId
     *            ID of the process
     * @param error
     *            description of the error
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public static void storeFailure(Integer processId, String error) throws DAOException {
        getEngine().storeResult(DerivationResult.failed(processId, error));
    }

    /**
     * Returns the stored tokens of a process.
     *
     * @param processId
     *            ID of the process
     * @return the tokens, or {@code null} if the process has no fulltext
     *         search data
     */
    public static String getTokens(Integer processId) {
        try (Session session = HibernateUtil.getSession()) {
            DerivedProcessIndex row = session.get(DerivedProcessIndex.class, processId);
            return Objects.nonNull(row) ? row.getTokens() : null;
        }
    }

    /**
     * Removes the stored tokens of processes, but not what is known about
     * them, like a restored backup that leaves out the derived data.
     *
     * @param processIds
     *            IDs of the processes
     */
    public static void loseTokens(List<Integer> processIds) {
        try (Session session = HibernateUtil.getSession()) {
            session.beginTransaction();
            session.createMutationQuery("DELETE FROM DerivedProcessIndex d WHERE d.id IN (:ids)")
                    .setParameter("ids", processIds).executeUpdate();
            session.getTransaction().commit();
        }
    }
}
