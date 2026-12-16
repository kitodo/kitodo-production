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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.kitodo.MockDatabase;
import org.kitodo.data.database.beans.DerivationState;
import org.kitodo.data.database.beans.DerivationProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.derivation.ProcessMetadata;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.production.services.ServiceManager;

public class DerivationEngineJobIT {

    private final DerivationEngine<DerivationProcess> engine = ProcessIndexTestData.getEngine();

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
        assertTrue(DerivationService.getInstance().checkBufferPool().isEmpty());
        assertTrue(DerivationService.getInstance().checkStopwords().isEmpty());
        assertTrue(DerivationService.getInstance().checkMinTokenSize().isEmpty());
        // nor a fulltext index that needs a clean-up
        assertFalse(engine.optimizeOutputs());
    }

    @Test
    public void shouldOptimizeOutputsOnlyOnRequest() throws Exception {
        DerivationEngineJob job = new DerivationEngineJob(engine, null);
        assertFalse(job.isOutputOptimizationRequested());

        job.requestOutputOptimization();
        assertTrue(job.isOutputOptimizationRequested());
        job.cancelOutputOptimizationRequest();
        assertFalse(job.isOutputOptimizationRequested());

        job.requestOutputOptimization();
        job.run(new DerivationJobContext(500, 100, 1, 60));
        assertFalse(job.isOutputOptimizationRequested(), "the run must take the request");
    }

    @Test
    public void shouldCreateMissingRowsAndRebuildAllRowsOnRequest() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        assertFalse(processIds.isEmpty());
        engine.removeDerivationData(processIds);
        assertEquals(processIds.size(), engine.countAll().missing());

        DerivationEngineJob job = new DerivationEngineJob(engine, null);
        job.run(new DerivationJobContext(500, 100, 1, 60));
        assertEquals(0, engine.countAll().missing());
        assertEquals(processIds.size(), engine.countDerived());

        job.requestFullRebuild();
        assertTrue(job.isFullRebuildRequested());
        DerivationJobContext context = new DerivationJobContext(500, 100, 1, 60);
        job.run(context);
        assertFalse(job.isFullRebuildRequested());
        assertEquals(0, engine.countOutdatedOrStale());
        assertTrue(context.getProcessedCount() >= processIds.size(),
            "All rows must be derived again, but only " + context.getProcessedCount() + " were");
    }

    @Test
    public void shouldDeriveDegradedAndFailedRowsAgain() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));
        int degradedId = processIds.get(0);
        int failedId = processIds.get(1);
        // as if a file could not be read for a moment
        ProcessIndexTestData.storeTokens(degradedId, "stale", List.of("cannot read meta.xml for a moment"));
        ProcessIndexTestData.storeFailure(failedId, "IllegalStateException: temporary");
        assertEquals(List.of(degradedId, failedId), engine.getIncompleteKeys(0, Integer.MAX_VALUE).stream()
                .filter(id -> id == degradedId || id == failedId).toList());

        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));

        assertNotEquals("stale", ProcessIndexTestData.getTokens(degradedId));
        assertNotEquals("cannot read meta.xml for a moment", engine.getState(degradedId).getError());
        assertNotEquals("IllegalStateException: temporary", engine.getState(failedId).getError());
    }

    @Test
    public void shouldDeriveRowWithMissingMetaXmlOnlyWhenTheFileAppears() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        int withoutFileId = processIds.stream().filter(id -> !Files.exists(ProcessMetadata.getMetaXmlPath(id)))
                .findFirst().orElseThrow();
        Path metaXml = ProcessMetadata.getMetaXmlPath(withoutFileId);
        boolean directoryCreated = !Files.exists(metaXml.getParent());
        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));
        try {
            DerivationState state = engine.getState(withoutFileId);
            assertEquals(DerivationStatus.OK, state.getStatus(), state.getError());
            assertTrue(state.getWarning().contains("no meta.xml file"), state.getWarning());
            // complete with a warning: not derived again by every full check
            assertFalse(engine.getIncompleteKeys(0, Integer.MAX_VALUE).contains(withoutFileId));

            Files.createDirectories(metaXml.getParent());
            Files.writeString(metaXml, "<mets:mets xmlns:mets=\"http://www.loc.gov/METS/\"/>");
            new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));

            // the check for changed files has found the new file
            state = engine.getState(withoutFileId);
            assertNull(state.getWarning());
        } finally {
            Files.deleteIfExists(metaXml);
            if (directoryCreated) {
                Files.deleteIfExists(metaXml.getParent());
            }
        }
    }

    @Test
    public void shouldDeriveOnlyPendingRowsWhenStartedByChanges() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));
        int degradedId = processIds.get(0);
        int staleId = processIds.get(1);
        ProcessIndexTestData.storeTokens(degradedId, "degraded", List.of("cannot read meta.xml for a moment"));
        ProcessIndexTestData.storeTokens(staleId, "old project title", List.of());
        engine.markStale(List.of(staleId));

        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60,
                DerivationRunRequest.PENDING_CHANGES));

        assertNotEquals("old project title", ProcessIndexTestData.getTokens(staleId));
        assertFalse(engine.getState(staleId).isStale());
        // incomplete rows are only tried again by a full check
        assertEquals("degraded", ProcessIndexTestData.getTokens(degradedId));

        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));
        assertNotEquals("degraded", ProcessIndexTestData.getTokens(degradedId));
    }

    @Test
    public void shouldDeriveLostTokensAgainOnlyInFullCheck() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));
        int lostId = processIds.get(0);
        // like a restored backup without the derivation data
        ProcessIndexTestData.loseTokens(List.of(lostId));

        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60,
                DerivationRunRequest.PENDING_CHANGES));
        assertNull(ProcessIndexTestData.getTokens(lostId));

        new DerivationEngineJob(engine, null).run(new DerivationJobContext(500, 100, 1, 60));
        assertNotNull(ProcessIndexTestData.getTokens(lostId));
        assertFalse(engine.getState(lostId).isStale());
        assertFalse(engine.hasLostOutputs());
    }
}
