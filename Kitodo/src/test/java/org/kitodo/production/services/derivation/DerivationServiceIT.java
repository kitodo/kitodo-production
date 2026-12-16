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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kitodo.MockDatabase;
import org.kitodo.data.database.beans.DerivationProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.production.services.ServiceManager;

public class DerivationServiceIT {

    private final DerivationEngine<DerivationProcess> engine = ProcessIndexTestData.getEngine();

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
        DerivationService service = DerivationService.getInstance();
        assertFalse(service.hasMoreMissingRowsThanPercent(0), "no row is missing");

        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        engine.removeDerivationData(List.of(processIds.getFirst()));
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

    @Test
    public void shouldCountLostTokensAsMissingRows() throws Exception {
        DerivationService service = DerivationService.getInstance();
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        // like a restored backup without the derivation data
        ProcessIndexTestData.loseTokens(processIds);
        try {
            assertEquals(0, engine.countAll().missing(), "all processes still count as derived");
            assertTrue(service.hasMoreMissingRowsThanPercent(99), "but none of them can be found");

            new EngineDerivationJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));

            assertFalse(service.hasMoreMissingRowsThanPercent(0), "a full check derives the lost data again");
            assertFalse(engine.hasLostOutputs());
            assertTrue(processIds.stream().allMatch(id -> Objects.nonNull(ProcessIndexTestData.getTokens(id))));
        } finally {
            MockDatabase.deriveAllData();
        }
    }
}
