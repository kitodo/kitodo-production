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

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import jakarta.persistence.PersistenceException;

import org.hibernate.Session;
import org.kitodo.data.database.beans.Comment;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.exceptions.DAOException;

public class CommentDAO extends BaseDAO<Comment> {

    @Override
    public Comment getById(Integer commentId) throws DAOException {
        Comment comment = retrieveObject(Comment.class, commentId);
        if (comment == null) {
            throw new DAOException("Object cannot be found in database");
        }
        return comment;
    }

    @Override
    public List<Comment> getAll() throws DAOException {
        return retrieveAllObjects(Comment.class);
    }

    @Override
    public List<Comment> getAll(int offset, int size) throws DAOException {
        return retrieveObjects("FROM Comment ORDER BY id ASC", offset, size);
    }

    @Override
    public List<Comment> getAllNotIndexed(int offset, int size) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void remove(Integer commentId) throws DAOException {
        Integer processId = getProcessId(commentId);
        removeObject(Comment.class, commentId);
        DerivedDataRegistry.sourcesSaved(Process.class, Collections.singletonList(processId));
    }

    @Override
    public void remove(Comment comment) throws DAOException {
        super.remove(comment);
        DerivedDataRegistry.sourcesSaved(Process.class, Collections.singletonList(getProcessId(comment)));
    }

    /**
     * Saves a comment, and updates the search tokens of its process.
     *
     * @param comment
     *            comment to save
     * @throws DAOException
     *             if the comment cannot be saved
     */
    @Override
    public void save(Comment comment) throws DAOException {
        storeObject(comment);
        DerivedDataRegistry.sourcesSaved(Process.class, Collections.singletonList(getProcessId(comment)));
    }

    private static Integer getProcessId(Comment comment) {
        return Objects.nonNull(comment.getProcess()) ? comment.getProcess().getId() : null;
    }

    private static Integer getProcessId(Integer commentId) throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            return session.createQuery("SELECT c.process.id FROM Comment c WHERE c.id = :id", Integer.class)
                    .setParameter("id", commentId).uniqueResult();
        } catch (PersistenceException e) {
            throw new DAOException(e);
        }
    }

    public List<Comment> getAllByProcess(Process process) {
        return getByQuery("FROM Comment WHERE process.id = :processId ORDER BY id ASC",
                Collections.singletonMap("processId", process.getId()));
    }

    /**
     * Get all comments by task ordered by id ascending.
     *
     * @param task
     *         The current task to get the comments for
     * @return List of comments
     */
    public List<Comment> getAllByTask(Task task) {
        return getByQuery("FROM Comment WHERE currentTask.id = :taskId ORDER BY id ASC",
                Collections.singletonMap("taskId", task.getId()));
    }

    /**
     * Save list of comments.
     *
     * @param list
     *            of commenss
     * @throws DAOException
     *             an exception that can be thrown from the underlying saveList()
     *             procedure failure.
     */
    public void saveList(List<Comment> list) throws DAOException {
        storeList(list);
        DerivedDataRegistry.sourcesSaved(Process.class, list.stream().map(CommentDAO::getProcessId).toList());
    }
}
