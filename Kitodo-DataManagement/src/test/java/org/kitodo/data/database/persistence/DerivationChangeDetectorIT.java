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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.hibernate.Session;
import org.hibernate.Transaction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.Batch;
import org.kitodo.data.database.beans.Comment;
import org.kitodo.data.database.beans.DerivationProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.beans.Project;
import org.kitodo.data.database.beans.Task;
import org.kitodo.data.database.derivation.DerivationDependency;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.derivation.ProcessIndexDerivation;
import org.kitodo.data.database.exceptions.DAOException;

/**
 * Tests that saves and removals in {@link BaseDAO} update the derivation data that
 * depends on them, as declared by the derivations, and only if needed.
 */
public class DerivationChangeDetectorIT {

    private final DerivationRegistry derivations = DerivationRegistry.getDerivations();
    private final DerivationEngine<?> engine = derivations.getEngineByName(ProcessIndexDerivation.NAME);
    private final ProjectDAO projectDAO = new ProjectDAO();
    private final ProcessDAO processDAO = new ProcessDAO();
    private final BatchDAO batchDAO = new BatchDAO();
    private final CommentDAO commentDAO = new CommentDAO();
    private final TaskDAO taskDAO = new TaskDAO();
    private final List<DerivationEngine<?>> notifiedEngines = new CopyOnWriteArrayList<>();
    private Project project;
    private final List<Process> processes = new ArrayList<>();

    @BeforeEach
    public void createProjectWithProcesses() throws Exception {
        derivations.setBackgroundUpdateListener(notifiedEngines::add);
        project = new Project();
        project.setTitle("Old Name");
        projectDAO.save(project);
        for (String title : List.of("First_Process", "Second_Process", "Third_Process")) {
            Process process = new Process();
            process.setTitle(title);
            process.setProject(project);
            processDAO.save(process);
            processes.add(process);
        }
        for (Process process : processes) {
            assertTrue(tokensOf(process).contains("oldname"));
        }
    }

    @AfterEach
    public void removeProjectWithProcesses() throws Exception {
        derivations.setSynchronousLimit(DerivationRegistry.DEFAULT_SYNCHRONOUS_LIMIT);
        derivations.setBackgroundUpdateListener(null);
        List<Integer> processIds = processes.stream().map(Process::getId).toList();
        engine.removeDerivationData(processIds);
        processes.clear();
        // with bulk deletes, as removing the processes one by one would save them again through the project
        try (Session session = HibernateUtil.getSession()) {
            Transaction transaction = session.beginTransaction();
            for (String entity : List.of("Comment", "Task")) {
                session.createMutationQuery("DELETE FROM " + entity + " WHERE process.id IN (:ids)")
                        .setParameter("ids", processIds).executeUpdate();
            }
            session.createMutationQuery("DELETE FROM Process WHERE id IN (:ids)").setParameter("ids", processIds)
                    .executeUpdate();
            session.createMutationQuery("DELETE FROM Project WHERE id = :id").setParameter("id", project.getId())
                    .executeUpdate();
            transaction.commit();
        }
    }

    @Test
    public void shouldDeriveRenamedProjectSynchronouslyUpToTheLimit() throws Exception {
        derivations.setSynchronousLimit(3);

        renameProject("New Name");

        for (Process process : processes) {
            assertTrue(tokensOf(process).contains("newname"), tokensOf(process));
            assertFalse(engine.getState(process.getId()).isStale());
        }
        assertTrue(notifiedEngines.isEmpty(), "Synchronous updates must not start the background job");
    }

    @Test
    public void shouldDeriveRenamedProjectInBackgroundAboveTheLimit() throws Exception {
        derivations.setSynchronousLimit(2);

        renameProject("New Name");

        for (Process process : processes) {
            // the rows keep their old data until the background job derives them
            assertTrue(tokensOf(process).contains("oldname"), tokensOf(process));
            assertTrue(engine.getState(process.getId()).isStale());
        }
        assertEquals(List.of(engine), notifiedEngines);
    }

    @Test
    public void shouldNotUpdateProcessesIfProjectTitleIsUnchanged() throws Exception {
        derivations.setSynchronousLimit(0);
        Date derivedBefore = derivedAt(processes.get(0));

        Project stored = projectDAO.getById(project.getId());
        stored.setActive(!stored.isActive());
        projectDAO.save(stored);

        assertEquals(0, engine.countAll().stale());
        assertEquals(derivedBefore, derivedAt(processes.get(0)));
        assertTrue(notifiedEngines.isEmpty());
    }

    @Test
    public void shouldDeriveSingleProcessSynchronouslyRegardlessOfTheLimit() throws Exception {
        derivations.setSynchronousLimit(0);
        Process process = processes.get(0);
        process.setTitle("Renamed_Process");

        processDAO.save(process);

        assertTrue(tokensOf(process).contains("_renamed"), tokensOf(process));
        assertFalse(engine.getState(process.getId()).isStale());
        assertTrue(notifiedEngines.isEmpty());
    }

    @Test
    public void shouldDeriveOnlyProcessesAddedToOrRemovedFromBatch() throws Exception {
        derivations.setSynchronousLimit(0);
        Batch batch = new Batch();
        batch.setTitle("Shelf Seven");
        batch.getProcesses().add(processes.get(0));
        batchDAO.save(batch);
        // a single process is derived synchronously
        assertTrue(tokensOf(processes.get(0)).contains("shelfseven"));
        try {
            batch = batchDAO.getById(batch.getId());
            batch.getProcesses().clear();
            batch.getProcesses().add(processes.get(1));
            batch.getProcesses().add(processes.get(2));
            batchDAO.save(batch);

            // all three changed membership, with an unchanged title
            assertEquals(List.of(processes.get(0).getId(), processes.get(1).getId(), processes.get(2).getId()),
                engine.getStaleKeys(0, 10));
            engine.derive(engine.getStaleKeys(0, 10));
            assertFalse(tokensOf(processes.get(0)).contains("shelfseven"));
            assertTrue(tokensOf(processes.get(1)).contains("shelfseven"));

            batch = batchDAO.getById(batch.getId());
            batch.getProcesses().remove(1);
            batchDAO.save(batch);
            // only the removed process, which as a single row is derived synchronously
            assertEquals(List.of(), engine.getStaleKeys(0, 10));
            assertFalse(tokensOf(processes.get(2)).contains("shelfseven"));
            assertTrue(tokensOf(processes.get(1)).contains("shelfseven"));
        } finally {
            batchDAO.remove(batch.getId());
        }
        // the remaining member no longer has the batch title
        assertFalse(tokensOf(processes.get(1)).contains("shelfseven"));
    }

    @Test
    public void shouldDeriveProcessOfSavedAndRemovedComment() throws Exception {
        Process process = processes.get(0);
        Comment comment = new Comment();
        comment.setMessage("Pergament damaged");
        comment.setProcess(process);

        commentDAO.save(comment);
        assertTrue(tokensOf(process).contains("pergament"), tokensOf(process));

        commentDAO.remove(comment.getId());
        assertFalse(tokensOf(process).contains("pergament"), tokensOf(process));
    }

    @Test
    public void shouldRefuseRemovalIfDependentProcessesCannotBeRead() throws Exception {
        Process process = processes.get(0);
        Comment comment = new Comment();
        comment.setMessage("Pergament damaged");
        comment.setProcess(process);
        commentDAO.save(comment);
        // a derivation whose query for the processes of a comment fails
        DerivationEngine<?> failing = new DerivationEngine<>(new ProcessIndexDerivation() {
            @Override
            public List<DerivationDependency> getDependencies() {
                return List.of(DerivationDependency.of(Comment.class, "message",
                    "SELECT x.id, x.noSuchAttribute FROM Comment x WHERE x.id IN (:ids)", true));
            }
        }, changed -> { });

        assertThrows(DAOException.class,
            () -> DerivationChangeDetector.beforeRemove(Comment.class, comment.getId(), List.of(failing)),
            "the comment must not be removed if its process cannot be found afterwards");

        // with a working query the removal goes on
        commentDAO.remove(comment.getId());
        assertFalse(tokensOf(process).contains("pergament"), tokensOf(process));
    }

    @Test
    public void shouldDeriveProcessOnlyIfTaskTitleHasChanged() throws Exception {
        Process process = processes.get(0);
        Task task = new Task();
        task.setTitle("Scanning");
        task.setProcess(process);
        taskDAO.save(task);
        assertTrue(tokensOf(process).contains("scanning"), tokensOf(process));
        Date derivedBefore = derivedAt(process);
        Thread.sleep(20);

        task = taskDAO.getById(task.getId());
        task.setOrdering(3);
        taskDAO.save(task);
        assertEquals(derivedBefore, derivedAt(process), "An unchanged title must not derive the process again");

        task = taskDAO.getById(task.getId());
        task.setTitle("Quality control");
        taskDAO.save(task);
        assertTrue(tokensOf(process).contains("quality"), tokensOf(process));
        assertFalse(tokensOf(process).contains("scanning"), tokensOf(process));
    }

    @Test
    public void shouldRemoveRowOfRemovedProcess() throws Exception {
        Process process = processes.remove(2);

        processDAO.remove(process.getId());

        assertNull(engine.getState(process.getId()));
        try (Session session = HibernateUtil.getSession()) {
            assertNull(session.get(DerivationProcess.class, process.getId()));
        }
    }

    /**
     * Renames the test project and saves it.
     */
    private void renameProject(String title) throws Exception {
        Project stored = projectDAO.getById(project.getId());
        stored.setTitle(title);
        projectDAO.save(stored);
    }

    /**
     * Returns the stored search tokens of a process.
     */
    private String tokensOf(Process process) {
        try (Session session = HibernateUtil.getSession()) {
            return session.get(DerivationProcess.class, process.getId()).getTokens();
        }
    }

    /**
     * Returns when the row of a process was derived.
     */
    private Date derivedAt(Process process) throws Exception {
        return engine.getState(process.getId()).getDerivedAt();
    }
}
