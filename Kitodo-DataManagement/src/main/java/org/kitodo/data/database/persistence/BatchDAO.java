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
import java.util.List;
import java.util.Objects;

import jakarta.persistence.PersistenceException;

import org.hibernate.Session;
import org.kitodo.data.database.beans.Batch;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * The class BatchDAO provides for to create, restore, update and delete
 * {@link org.kitodo.data.database.beans.Batch} objects by Hibernate.
 *
 * @author Matthias Ronge &lt;matthias.ronge@zeutschel.de&gt;
 */
public class BatchDAO extends BaseDAO<Batch> {

    /**
     * Saves a batch, and updates the search tokens of its processes, which contain
     * the batch title.
     *
     * @param batch
     *            batch to save
     * @throws DAOException
     *             if the batch cannot be saved
     */
    @Override
    public void save(Batch batch) throws DAOException {
        storeObject(batch);
        DerivedDataRegistry.sourcesSaved(Process.class, getProcessIds(Collections.singletonList(batch.getId())));
    }

    @Override
    public Batch getById(Integer id) throws DAOException {
        Batch batch = retrieveObject(Batch.class, id);
        if (batch == null) {
            throw new DAOException("Object cannot be found in database");
        }
        return batch;
    }

    @Override
    public List<Batch> getAll() throws DAOException {
        return retrieveAllObjects(Batch.class);
    }

    @Override
    public List<Batch> getAll(int offset, int size) throws DAOException {
        return retrieveObjects("FROM Batch ORDER BY id ASC", offset, size);
    }

    @Override
    public List<Batch> getAllNotIndexed(int offset, int size) throws DAOException {
        return retrieveObjects("FROM Batch WHERE indexAction = 'INDEX' OR indexAction IS NULL ORDER BY id ASC", offset,
            size);
    }

    @Override
    public void remove(Integer id) throws DAOException {
        List<Integer> processIds = getProcessIds(Collections.singletonList(id));
        removeObject(Batch.class, id);
        DerivedDataRegistry.sourcesSaved(Process.class, processIds);
    }

    @Override
    public void remove(Batch batch) throws DAOException {
        List<Integer> processIds = getProcessIds(Collections.singletonList(batch.getId()));
        super.remove(batch);
        DerivedDataRegistry.sourcesSaved(Process.class, processIds);
    }

    /**
     * Removes all batches specified by the given IDs from
     * the database.
     *
     * @param ids
     *            of batches to delete
     * @throws DAOException
     *             if the current session can't be retrieved or an exception is
     *             thrown while performing the rollback
     */
    public void removeAll(Iterable<Integer> ids) throws DAOException {
        List<Integer> batchIds = new ArrayList<>();
        ids.forEach(batchIds::add);
        List<Integer> processIds = getProcessIds(batchIds);
        for (Integer id : batchIds) {
            removeObject(Batch.class, id);
        }
        DerivedDataRegistry.sourcesSaved(Process.class, processIds);
    }

    private static List<Integer> getProcessIds(Collection<Integer> batchIds) throws DAOException {
        List<Integer> ids = batchIds.stream().filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }
        try (Session session = HibernateUtil.getSession()) {
            return new ArrayList<>(
                    session.createQuery("SELECT DISTINCT p.id FROM Batch b JOIN b.processes p WHERE b.id IN (:ids)",
                        Integer.class).setParameter("ids", ids).list());
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }
}
