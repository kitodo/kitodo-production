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
import org.kitodo.data.database.beans.DerivedProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derived.ProcessTokens;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.kitodo.data.database.persistence.DerivedDataRegistry;
import org.kitodo.production.services.ServiceManager;

public class DerivedTableJobIT {

    private final DerivedDAO<DerivedProcess> derivedProcessDAO = DerivedDataRegistry.getDao(DerivedProcess.class);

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
        // nor a fulltext index that needs a clean-up after a full rebuild
        assertFalse(derivedProcessDAO.cleanUpFulltextIndex());
    }

    @Test
    public void shouldCreateMissingRowsAndRebuildAllRowsOnRequest() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        assertFalse(processIds.isEmpty());
        derivedProcessDAO.removeRows(processIds);
        assertEquals(processIds.size(), derivedProcessDAO.countWithoutRow());

        DerivedTableJob job = new DerivedTableJob(derivedProcessDAO, null);
        job.run(new DerivedDataJobContext(500, 100, 1, 60));
        assertEquals(0, derivedProcessDAO.countWithoutRow());
        assertEquals(processIds.size(), derivedProcessDAO.countRows());

        job.requestFullRebuild();
        assertTrue(job.isFullRebuildRequested());
        DerivedDataJobContext context = new DerivedDataJobContext(500, 100, 1, 60);
        job.run(context);
        assertFalse(job.isFullRebuildRequested());
        assertEquals(0, derivedProcessDAO.countOutdatedOrStale());
        assertTrue(context.getProcessedCount() >= processIds.size(),
            "All rows must be derived again, but only " + context.getProcessedCount() + " were");
    }

    @Test
    public void shouldDeriveDegradedAndFailedRowsAgain() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        new DerivedTableJob(derivedProcessDAO, null).run(new DerivedDataJobContext(500, 100, 1, 60));
        int degradedId = processIds.get(0);
        int failedId = processIds.get(1);
        // as if a file could not be read for a moment
        derivedProcessDAO.save(new DerivedProcess(degradedId, "stale", null, List.of("cannot read meta.xml for a moment")));
        derivedProcessDAO.save(DerivedProcess.createFailed(failedId, "IllegalStateException: temporary"));
        assertEquals(List.of(degradedId, failedId), derivedProcessDAO.getIdsOfIncompleteRows(0, Integer.MAX_VALUE).stream()
                .filter(id -> id == degradedId || id == failedId).toList());

        new DerivedTableJob(derivedProcessDAO, null).run(new DerivedDataJobContext(500, 100, 1, 60));

        DerivedProcess degraded = derivedProcessDAO.getById(degradedId);
        assertNotEquals("stale", degraded.getTokens());
        assertNotEquals("cannot read meta.xml for a moment", degraded.getDerivedError());
        assertNotEquals("IllegalStateException: temporary", derivedProcessDAO.getById(failedId).getDerivedError());
    }

    @Test
    public void shouldDeriveRowWithMissingMetaXmlOnlyWhenTheFileAppears() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        int withoutFileId = processIds.stream().filter(id -> !Files.exists(ProcessTokens.getMetaXmlPath(id)))
                .findFirst().orElseThrow();
        Path metaXml = ProcessTokens.getMetaXmlPath(withoutFileId);
        boolean directoryCreated = !Files.exists(metaXml.getParent());
        new DerivedTableJob(derivedProcessDAO, null).run(new DerivedDataJobContext(500, 100, 1, 60));
        try {
            DerivedProcess row = derivedProcessDAO.getById(withoutFileId);
            assertEquals(DerivationStatus.OK, row.getDerivedStatus(), row.getDerivedError());
            assertTrue(row.getDerivedWarning().contains("no meta.xml file"), row.getDerivedWarning());
            // complete with a warning: not derived again by every full check
            assertFalse(derivedProcessDAO.getIdsOfIncompleteRows(0, Integer.MAX_VALUE).contains(withoutFileId));

            Files.createDirectories(metaXml.getParent());
            Files.writeString(metaXml, "<mets:mets xmlns:mets=\"http://www.loc.gov/METS/\"/>");
            new DerivedTableJob(derivedProcessDAO, null).run(new DerivedDataJobContext(500, 100, 1, 60));

            // the fingerprint check has found the new file
            row = derivedProcessDAO.getById(withoutFileId);
            assertNotNull(row.getMetaXmlMtime());
            assertNull(row.getDerivedWarning());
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
        new DerivedTableJob(derivedProcessDAO, null).run(new DerivedDataJobContext(500, 100, 1, 60));
        int degradedId = processIds.get(0);
        int staleId = processIds.get(1);
        derivedProcessDAO.save(new DerivedProcess(degradedId, "degraded", null, List.of("cannot read meta.xml for a moment")));
        derivedProcessDAO.save(new DerivedProcess(staleId, "old project title", null));
        derivedProcessDAO.markStale(List.of(staleId));

        new DerivedTableJob(derivedProcessDAO, null).run(new DerivedDataJobContext(500, 100, 1, 60,
                DerivedDataRunRequest.PENDING_CHANGES));

        DerivedProcess stale = derivedProcessDAO.getById(staleId);
        assertNotEquals("old project title", stale.getTokens());
        assertFalse(stale.isDerivedStale());
        // incomplete rows are only tried again by a full check
        assertEquals("degraded", derivedProcessDAO.getById(degradedId).getTokens());

        new DerivedTableJob(derivedProcessDAO, null).run(new DerivedDataJobContext(500, 100, 1, 60));
        assertNotEquals("degraded", derivedProcessDAO.getById(degradedId).getTokens());
    }
}
