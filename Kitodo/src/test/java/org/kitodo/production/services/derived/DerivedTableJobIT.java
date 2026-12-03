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

    private final DerivedDAO<DerivedProcess> dao = DerivedDataRegistry.get(DerivedProcess.class);

    @BeforeAll
    public static void prepareDatabase() throws Exception {
        MockDatabase.insertProcessesFull();
    }

    @AfterAll
    public static void cleanDatabase() throws Exception {
        MockDatabase.cleanDatabase();
    }

    @Test
    public void shouldCreateMissingRowsAndRebuildAllRowsOnRequest() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        assertFalse(processIds.isEmpty());
        dao.remove(processIds);
        assertEquals(processIds.size(), dao.countWithoutRow());

        DerivedTableJob job = new DerivedTableJob(dao, null);
        job.run(new DerivedDataJobContext(500, 100, 1, 60));
        assertEquals(0, dao.countWithoutRow());
        assertEquals(processIds.size(), dao.count());

        job.requestFullRebuild();
        assertTrue(job.isFullRebuildRequested());
        DerivedDataJobContext context = new DerivedDataJobContext(500, 100, 1, 60);
        job.run(context);
        assertFalse(job.isFullRebuildRequested());
        assertEquals(0, dao.countOutdated());
        assertTrue(context.getProcessedCount() >= processIds.size(),
            "All rows must be derived again, but only " + context.getProcessedCount() + " were");
    }
}
