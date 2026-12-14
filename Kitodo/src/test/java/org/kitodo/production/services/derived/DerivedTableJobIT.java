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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kitodo.MockDatabase;
import org.kitodo.data.database.beans.DerivedProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.kitodo.data.database.persistence.DerivedDataRegistry;
import org.kitodo.production.services.ServiceManager;

public class DerivedTableJobIT {

    private final DerivedDAO<DerivedProcess> dao = DerivedDataRegistry.getDao(DerivedProcess.class);

    @BeforeAll
    public static void prepareDatabase() throws Exception {
        MockDatabase.insertProcessesFull();
    }

    @AfterAll
    public static void cleanDatabase() throws Exception {
        MockDatabase.cleanDatabase();
    }

    @Test
    public void shouldSkipTheDatabaseChecksOnTestDatabase() throws Exception {
        // the test database is H2, which has no InnoDB buffer pool and no stopwords
        assertTrue(DerivedDataService.getInstance().checkBufferPool().isEmpty());
        assertTrue(DerivedDataService.getInstance().checkStopwords().isEmpty());
    }

    @Test
    public void shouldCreateMissingRowsAndRebuildAllRowsOnRequest() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        assertFalse(processIds.isEmpty());
        dao.removeRows(processIds);
        assertEquals(processIds.size(), dao.countWithoutRow());

        DerivedTableJob job = new DerivedTableJob(dao, null);
        job.run(new DerivedDataJobContext(500, 100, 1, 60));
        assertEquals(0, dao.countWithoutRow());
        assertEquals(processIds.size(), dao.countRows());

        job.requestFullRebuild();
        assertTrue(job.isFullRebuildRequested());
        DerivedDataJobContext context = new DerivedDataJobContext(500, 100, 1, 60);
        job.run(context);
        assertFalse(job.isFullRebuildRequested());
        assertEquals(0, dao.countOutdatedOrStale());
        assertTrue(context.getProcessedCount() >= processIds.size(),
            "All rows must be derived again, but only " + context.getProcessedCount() + " were");
    }

    @Test
    public void shouldDeriveDegradedAndFailedRowsAgain() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        new DerivedTableJob(dao, null).run(new DerivedDataJobContext(500, 100, 1, 60));
        int degradedId = processIds.get(0);
        int failedId = processIds.get(1);
        // as if a file could not be read for a moment
        dao.save(new DerivedProcess(degradedId, "stale", null, List.of("cannot read meta.xml for a moment")));
        dao.save(DerivedProcess.createFailed(failedId, "IllegalStateException: temporary"));
        assertEquals(List.of(degradedId, failedId), dao.getIdsOfIncompleteRows(0, Integer.MAX_VALUE).stream()
                .filter(id -> id == degradedId || id == failedId).toList());

        new DerivedTableJob(dao, null).run(new DerivedDataJobContext(500, 100, 1, 60));

        DerivedProcess degraded = dao.getById(degradedId);
        assertNotEquals("stale", degraded.getTokens());
        assertNotEquals("cannot read meta.xml for a moment", degraded.getDerivedError());
        assertNotEquals("IllegalStateException: temporary", dao.getById(failedId).getDerivedError());
    }

    @Test
    public void shouldDeriveOnlyPendingRowsWhenStartedByChanges() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        new DerivedTableJob(dao, null).run(new DerivedDataJobContext(500, 100, 1, 60));
        int degradedId = processIds.get(0);
        int staleId = processIds.get(1);
        dao.save(new DerivedProcess(degradedId, "degraded", null, List.of("cannot read meta.xml for a moment")));
        dao.save(new DerivedProcess(staleId, "old project title", null));
        dao.markStale(List.of(staleId));

        new DerivedTableJob(dao, null).run(new DerivedDataJobContext(500, 100, 1, 60,
                DerivedDataRunRequest.PENDING_CHANGES));

        DerivedProcess stale = dao.getById(staleId);
        assertNotEquals("old project title", stale.getTokens());
        assertFalse(stale.isDerivedStale());
        // incomplete rows are only tried again by a full check
        assertEquals("degraded", dao.getById(degradedId).getTokens());

        new DerivedTableJob(dao, null).run(new DerivedDataJobContext(500, 100, 1, 60));
        assertNotEquals("degraded", dao.getById(degradedId).getTokens());
    }
}
