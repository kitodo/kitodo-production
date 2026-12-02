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

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import jakarta.persistence.PersistenceException;

import org.hibernate.Session;
import org.kitodo.data.database.beans.DerivedProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.HibernateUtil;

/**
 * Computes the rows of {@link DerivedProcess}: the search tokens of a process,
 * from its database relations and its meta.xml file. The modification time of
 * meta.xml is the fingerprint of the external data, so changes made to the file
 * outside of Kitodo are found by the background job.
 */
public class ProcessDerivation implements Derivation<DerivedProcess> {

    @Override
    public Class<DerivedProcess> getBeanClass() {
        return DerivedProcess.class;
    }

    @Override
    public Class<?> getSourceClass() {
        return Process.class;
    }

    @Override
    public int getCurrentVersion() {
        return DerivedProcess.CURRENT_VERSION;
    }

    /**
     * Computes the rows. The data of the processes is read with four projection
     * queries in a short read-only session, then the tokens are built without
     * database access (this reads the meta.xml files). Problems such as an
     * unreadable meta.xml file make the row degraded; an unexpected error for one
     * process makes only its row failed.
     */
    @Override
    public List<DerivedProcess> derive(List<Integer> processIds) throws DAOException {
        List<DerivedProcess> rows = new ArrayList<>(processIds.size());
        for (ProcessTokens.Source source : loadSources(processIds)) {
            try {
                ProcessTokens tokens = ProcessTokens.of(source);
                rows.add(new DerivedProcess(source.id(), tokens.getTokens(), tokens.getMetaXmlMtime(),
                        tokens.getProblems()));
            } catch (RuntimeException e) {
                rows.add(failed(source.id(), Derivation.describe(e)));
            }
        }
        return rows;
    }

    @Override
    public DerivedProcess failed(Integer processId, String error) {
        return DerivedProcess.failed(processId, error);
    }

    @Override
    public String getFingerprintAttribute() {
        return "metaXmlMtime";
    }

    /**
     * Returns the modification time of the meta.xml file of the process. The times
     * are compared for difference, not for "newer", because restoring a backup can
     * make a file older, and some file systems store times only in steps of 2
     * seconds.
     */
    @Override
    public Object readCurrentFingerprint(Integer processId) {
        return ProcessTokens.getModificationTime(ProcessTokens.getMetaXmlPath(processId));
    }

    @Override
    public String getName() {
        return "process";
    }

    /**
     * Loads the data the tokens are made of, for up to a few hundred processes,
     * with four queries.
     */
    private static Collection<ProcessTokens.Source> loadSources(List<Integer> ids) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            Map<Integer, ProcessTokens.Source> sources = new LinkedHashMap<>();
            for (Object[] row : session.createQuery("SELECT p.id, p.title, project.title, ruleset.file "
                    + "FROM Process p LEFT JOIN p.project project LEFT JOIN p.ruleset ruleset "
                    + "WHERE p.id IN (:ids) ORDER BY p.id",
                Object[].class).setParameter("ids", ids).list()) {
                Integer id = (Integer) row[0];
                sources.put(id, new ProcessTokens.Source(id, (String) row[1], (String) row[2], (String) row[3],
                        new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
            }
            if (sources.isEmpty()) {
                return sources.values();
            }
            addTexts(session, "SELECT p.id, b.title FROM Batch b JOIN b.processes p WHERE p.id IN (:ids) ORDER BY b.id",
                ids, sources, ProcessTokens.Source::batchTitles);
            addTexts(session, "SELECT t.process.id, t.title FROM Task t WHERE t.process.id IN (:ids) ORDER BY t.id",
                ids, sources, ProcessTokens.Source::taskTitles);
            addTexts(session,
                "SELECT c.process.id, c.message FROM Comment c WHERE c.process.id IN (:ids) ORDER BY c.id", ids,
                sources, ProcessTokens.Source::comments);
            return sources.values();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    private static void addTexts(Session session, String hql, List<Integer> ids,
            Map<Integer, ProcessTokens.Source> sources, Function<ProcessTokens.Source, List<String>> list) {
        for (Object[] row : session.createQuery(hql, Object[].class).setParameter("ids", ids).list()) {
            ProcessTokens.Source source = sources.get((Integer) row[0]);
            if (Objects.nonNull(source) && Objects.nonNull(row[1])) {
                list.apply(source).add((String) row[1]);
            }
        }
    }
}
