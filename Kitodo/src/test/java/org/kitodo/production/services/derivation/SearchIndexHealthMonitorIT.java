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

package org.kitodo.production.services.derivation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.Predicate;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kitodo.MockDatabase;
import org.kitodo.data.database.beans.DerivationProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.production.services.ServiceManager;

public class SearchIndexHealthMonitorIT {

    private static final long WAIT_MILLIS = 20_000;

    private final DerivationEngine<DerivationProcess> engine = ProcessIndexTestData.getEngine();

    @BeforeAll
    public static void prepareDatabase() throws Exception {
        MockDatabase.insertProcessesFull();
    }

    @AfterAll
    public static void cleanDatabase() throws Exception {
        MockDatabase.cleanDatabase();
    }

    @BeforeEach
    @AfterEach
    public void deriveAllRows() throws Exception {
        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));
    }

    @Test
    public void shouldCountPendingRowsAndErrors() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        SearchIndexHealth before = SearchIndexHealthMonitor.countProcessRows();
        assertEquals(processIds.size(), before.sourceCount());
        assertEquals(0, before.pendingCount(), "after a full run, no row may be pending");

        // a different process for each change, so that they do not undo each other
        Integer okId = processIds.stream().skip(2).filter(this::isOk).findFirst().orElseThrow();
        engine.markStale(List.of(processIds.get(0)));
        engine.removeDerivationData(List.of(processIds.get(1)));
        ProcessIndexTestData.storeFailure(okId, "IllegalStateException: cannot read");

        SearchIndexHealth after = SearchIndexHealthMonitor.countProcessRows();
        assertEquals(2, after.pendingCount(), "a stale and a missing row must be pending");
        assertEquals(before.errorCount() + 1, after.errorCount(), "a single failed row must count");
        assertTrue(after.hasErrors());
        assertEquals((processIds.size() - 2) * 100 / processIds.size(), after.getCurrentPercent());
    }

    @Test
    public void shouldCountAgainOnlyAfterRowsChanged() throws Exception {
        SearchIndexHealthMonitor monitor = new SearchIndexHealthMonitor();
        monitor.start();
        try {
            SearchIndexHealth first = waitFor(monitor, health -> health.sourceCount() > 0);
            assertEquals(0, first.pendingCount());

            Integer processId = ServiceManager.getProcessService().getAll().getFirst().getId();
            engine.markStale(List.of(processId));
            assertEquals(1, waitFor(monitor, health -> health.pendingCount() > 0).pendingCount());
        } finally {
            monitor.stop();
        }
    }

    private boolean isOk(Integer processId) {
        try {
            return engine.getState(processId).getStatus() == DerivationStatus.OK;
        } catch (Exception e) {
            return false;
        }
    }

    private static SearchIndexHealth waitFor(SearchIndexHealthMonitor monitor, Predicate<SearchIndexHealth> condition)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (!condition.test(monitor.getCurrentHealth())) {
            assertTrue(System.currentTimeMillis() < deadline, "the monitor did not count in time");
            Thread.sleep(100);
        }
        return monitor.getCurrentHealth();
    }
}
