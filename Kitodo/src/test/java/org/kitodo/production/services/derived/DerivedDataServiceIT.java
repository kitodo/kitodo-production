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

public class DerivedDataServiceIT {

    private final DerivedDAO<DerivedProcess> derivedProcessDAO = DerivedDataRegistry.getDao(DerivedProcess.class);

    @BeforeAll
    public static void prepareDatabase() throws Exception {
        MockDatabase.insertProcessesFull();
        MockDatabase.deriveAllData();
    }

    @AfterAll
    public static void cleanDatabase() throws Exception {
        MockDatabase.cleanDatabase();
    }

    @Test
    public void shouldCompareMissingRowsWithAllowedPercent() throws Exception {
        DerivedDataService service = DerivedDataService.getInstance();
        assertFalse(service.hasMoreMissingRowsThanPercent(0), "no row is missing");

        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        derivedProcessDAO.removeRows(List.of(processIds.getFirst()));
        try {
            int missingPercent = (int) Math.ceil(100.0 / processIds.size());
            assertTrue(service.hasMoreMissingRowsThanPercent(0), "a single missing row exceeds 0 percent");
            assertTrue(service.hasMoreMissingRowsThanPercent(missingPercent - 1));
            assertFalse(service.hasMoreMissingRowsThanPercent(missingPercent), "the allowed share itself is not too much");
            assertFalse(service.hasMoreMissingRowsThanPercent(100));
        } finally {
            MockDatabase.deriveAllData();
        }
    }
}
