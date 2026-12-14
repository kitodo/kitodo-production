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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.hibernate.Session;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.DerivedProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derived.DerivedProblemRow;
import org.kitodo.data.database.derived.ProcessDerivation;
import org.kitodo.data.database.derived.ProcessTokens;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.fulltext.FulltextFunctionContributor;

public class DerivedProcessDaoIT {

    private final DerivedDAO<DerivedProcess> derivedProcessDAO = DerivedDataRegistry.getDao(DerivedProcess.class);

    @BeforeEach
    public void insertTokens() throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            session.beginTransaction();
            session.createMutationQuery("DELETE FROM DerivedProcess").executeUpdate();
            session.getTransaction().commit();
        }
        derivedProcessDAO.save(new DerivedProcess(101, "_pineseve __evesenip berlin titledocmain_berlin", null));
        derivedProcessDAO.save(new DerivedProcess(102, "xpineseve berlinx dresden", 1234L));
        derivedProcessDAO.save(new DerivedProcess(103, "", null));
    }

    @Test
    public void shouldReportEveryChangeOfRows() throws DAOException {
        AtomicInteger changes = new AtomicInteger();
        DerivedDataRegistry.setRowsChangedListener(dao -> changes.incrementAndGet());
        try {
            derivedProcessDAO.save(new DerivedProcess(104, "hamburg", null));
            assertEquals(1, changes.get(), "writing a row must be reported");
            derivedProcessDAO.markStale(List.of(101));
            assertEquals(2, changes.get(), "marking rows as stale must be reported");
            derivedProcessDAO.markStale(List.of());
            assertEquals(2, changes.get(), "marking no rows changes nothing");
            derivedProcessDAO.removeRows(List.of(104));
            assertEquals(3, changes.get(), "removing rows must be reported");
            derivedProcessDAO.markAllStale();
            assertEquals(4, changes.get(), "marking all rows as stale must be reported");
        } finally {
            DerivedDataRegistry.setRowsChangedListener(null);
        }
    }

    @Test
    public void shouldUpdateExistingRow() throws DAOException {
        derivedProcessDAO.save(new DerivedProcess(103, "leipzig", 42L));
        DerivedProcess row = derivedProcessDAO.getById(103);
        assertEquals("leipzig", row.getTokens());
        assertEquals(42L, row.getMetaXmlMtime());
        assertEquals(DerivedProcess.CURRENT_VERSION, row.getDerivedVersion());
        assertNotNull(row.getDerivedAt());
        assertEquals(3, derivedProcessDAO.countRows());
    }

    @Test
    public void shouldMatchWholeTokensOnly() {
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("berlin")));
        assertEquals(List.of(102), findProcessIds(fulltextMatchCondition("berlinx")));
        assertEquals(List.of(102), findProcessIds(fulltextMatchCondition("dresden")));
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("titledocmain_berlin")));
        assertEquals(List.of(), findProcessIds(fulltextMatchCondition("berl")));
    }

    @Test
    public void shouldNotTreatUnderscoreAsWildcard() {
        // with an unescaped LIKE, "_pineseve" would also match "xpineseve"
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("_pineseve")));
        assertEquals(List.of(), findProcessIds(fulltextMatchCondition("titledocmainxberlin")));
    }

    @Test
    public void shouldMatchPrefixes() {
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition(ProcessTokens.titlePrefix("pin") + "*")));
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition(ProcessTokens.titleSuffix("seve") + "*")));
        assertEquals(List.of(101, 102), findProcessIds(fulltextMatchCondition("berl*")));
        assertEquals(List.of(), findProcessIds(fulltextMatchCondition("erlin*")));
    }

    @Test
    public void shouldMatchAnyOptionalTerm() {
        assertEquals(List.of(101, 102), findProcessIds(fulltextMatchCondition("berlin dresden")));
        assertEquals(List.of(101, 102), findProcessIds(fulltextMatchCondition("(berlin dresden)")));
    }

    @Test
    public void shouldRequireAllRequiredTerms() {
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("+berlin +_pineseve")));
        assertEquals(List.of(), findProcessIds(fulltextMatchCondition("+berlin +dresden")));
        // optional terms do not matter if there are required terms
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("+berlin dresden")));
    }

    @Test
    public void shouldExcludeTerms() {
        assertEquals(List.of(102), findProcessIds(fulltextMatchCondition("+berl* -berlin")));
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("berlin dresden -xpineseve")));
        // as in MariaDB, excluded terms alone match nothing
        assertEquals(List.of(), findProcessIds(fulltextMatchCondition("-berlin")));
    }

    @Test
    public void shouldEvaluateNestedGroups() {
        assertEquals(List.of(101, 102), findProcessIds(fulltextMatchCondition("+(berlin dresden) +(_pin* xpin*)")));
        assertEquals(List.of(102), findProcessIds(fulltextMatchCondition("+(berlin dresden) -(+berlin +_pineseve)")));
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("+(berlin dresden) -(+berlinx +dresden)")));
    }

    @Test
    public void shouldExcludeTermsFromAllRows() throws DAOException {
        // rows derived by ProcessTokens have the token that every row has
        derivedProcessDAO.save(new DerivedProcess(104, "___ leipzig dresden", null));
        derivedProcessDAO.save(new DerivedProcess(105, "___ leipzig", null));
        derivedProcessDAO.save(new DerivedProcess(106, "___", null));
        assertEquals(List.of(105, 106), findProcessIds(fulltextMatchCondition("+___ -dresden")));
        assertEquals(List.of(106), findProcessIds(fulltextMatchCondition("+___ -dresden -leipzig")));
        assertEquals(List.of(105, 106), findProcessIds(fulltextMatchCondition("+___ -(+leipzig +dresden)")));
    }

    @Test
    public void shouldNegateAndCombine() {
        assertEquals(List.of(102, 103), findProcessIds("NOT " + fulltextMatchCondition("berlin")));
        assertEquals(List.of(103), findProcessIds("NOT " + fulltextMatchCondition("berlin dresden")));
        assertEquals(List.of(101, 102), findProcessIds(
            "(" + fulltextMatchCondition("berlin") + " OR " + fulltextMatchCondition("dresden") + ")"));
        assertEquals(List.of(101), findProcessIds(
            fulltextMatchCondition("berlin") + " AND NOT " + fulltextMatchCondition("dres*")));
    }

    @Test
    public void shouldGiveCorrectResultsWhenComparedToTrue() {
        // not recommended, as it does not use the index on MariaDB, but must not give
        // wrong results
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("berlin") + " = true"));
    }

    @Test
    public void shouldRejectInvalidQueries() {
        assertThrows(RuntimeException.class, () -> findProcessIds(fulltextMatchCondition("berlin' OR 1=1 OR 'x")));
        assertThrows(RuntimeException.class, () -> findProcessIds(fulltextMatchCondition("(berlin")));
    }

    @Test
    public void shouldRejectQueryParameters() {
        try (Session session = HibernateUtil.getSession()) {
            assertThrows(RuntimeException.class, () -> session
                    .createQuery("SELECT d.id FROM DerivedProcess d WHERE fulltext_match(d.tokens, :t)", Integer.class)
                    .setParameter("t", "berlin").list());
        }
    }

    @Test
    public void shouldWorkInEntityJoinWithProcess() throws DAOException {
        Process process = new Process();
        process.setTitle("PineSeve_313539383");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        try (Session session = HibernateUtil.getSession()) {
            List<Integer> ids = session
                    .createQuery("SELECT p.id FROM Process p JOIN DerivedProcess d "
                            + "ON d.id = p.id WHERE " + fulltextMatchCondition(ProcessTokens.titleSuffix("9383") + "*"),
                        Integer.class)
                    .list();
            assertEquals(List.of(process.getId()), ids);
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldDeriveOnSaveAndRemoveWithProcess() throws DAOException {
        Process process = new Process();
        process.setTitle("Derive_Me");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        Integer id = process.getId();

        DerivedProcess row = derivedProcessDAO.getById(id);
        assertNotNull(row, "Row should be written when the process is saved");
        assertTrue(row.getTokens().contains("_derive"));
        assertTrue(row.getTokens().contains(id.toString()));

        process.setTitle("Renamed_Process");
        processDAO.save(process);
        row = derivedProcessDAO.getById(id);
        assertTrue(row.getTokens().contains("_renamed"));
        assertTrue(!row.getTokens().contains("_derive"));

        processDAO.remove(process);
        assertNull(derivedProcessDAO.getById(id), "Row should be removed with the process");
    }

    @Test
    public void shouldFindProcessesWithoutRow() throws Exception {
        Process process = new Process();
        process.setTitle("Without_Row");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        try {
            derivedProcessDAO.removeRows(List.of(process.getId()));
            assertEquals(List.of(process.getId()), derivedProcessDAO.getIdsWithoutRow(0, 10));
            assertEquals(List.of(), derivedProcessDAO.getIdsWithoutRow(process.getId(), 10));

            derivedProcessDAO.derive(List.of(process.getId()));
            assertEquals(List.of(), derivedProcessDAO.getIdsWithoutRow(0, 10));
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldWriteTheSameNewRowsConcurrently() throws Exception {
        // several threads insert the same new rows at the same time: the upsert
        // must retry instead of failing on the duplicate key
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> writers = new ArrayList<>();
            for (int thread = 0; thread < 8; thread++) {
                final int writer = thread;
                writers.add(() -> {
                    for (int id = 1001; id <= 1050; id++) {
                        derivedProcessDAO.save(new DerivedProcess(id, "writer" + writer, null));
                    }
                    return null;
                });
            }
            for (Future<Void> result : executor.invokeAll(writers)) {
                result.get();
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(53, derivedProcessDAO.countRows());
        assertTrue(derivedProcessDAO.getById(1050).getTokens().startsWith("writer"));
    }

    @Test
    public void shouldReturnStoredModificationTimes() throws DAOException {
        List<Object[]> rows = derivedProcessDAO.getFingerprints(101, 10);
        assertEquals(2, rows.size());
        assertEquals(102, rows.get(0)[0]);
        assertEquals(1234L, rows.get(0)[1]);
        assertEquals(103, rows.get(1)[0]);
        assertNull(rows.get(1)[1]);
        assertEquals(List.of(), derivedProcessDAO.getIdsOfOutdatedRows(0, 10));
    }

    @Test
    public void shouldStoreAndFindFailedRows() throws DAOException {
        derivedProcessDAO.save(DerivedProcess.createFailed(104, "IllegalStateException: broken"));
        assertEquals(List.of(104), derivedProcessDAO.getIdsOfIncompleteRows(0, 10));
        assertEquals(Map.of(DerivationStatus.OK, 3L, DerivationStatus.FAILED, 1L), derivedProcessDAO.countByStatus());
        // failed rows are tried again anyway, so their fingerprints are not checked
        assertTrue(derivedProcessDAO.getFingerprints(0, 10).stream().noneMatch(row -> row[0].equals(104)));
        assertEquals("IllegalStateException: broken", derivedProcessDAO.getById(104).getDerivedError());
    }

    @Test
    public void shouldFindDegradedRowsAsIncomplete() throws DAOException {
        derivedProcessDAO.save(new DerivedProcess(104, "word", 1234L, List.of("cannot read meta.xml")));
        assertEquals(List.of(104), derivedProcessDAO.getIdsOfIncompleteRows(0, 10));
        List<DerivedProblemRow> incomplete = derivedProcessDAO.getRowsWithProblems(0, 10);
        assertEquals(List.of(new DerivedProblemRow(104, DerivationStatus.DEGRADED, "cannot read meta.xml", null)),
            incomplete);
        assertEquals(1, derivedProcessDAO.countIncomplete());
        assertEquals(0, derivedProcessDAO.countCompleteWithWarnings());
        assertEquals(List.of(), derivedProcessDAO.getRowsWithProblems(1, 10));
        // degraded rows are derived again anyway, so their fingerprints are not checked
        assertTrue(derivedProcessDAO.getFingerprints(0, 10).stream().noneMatch(row -> row[0].equals(104)));
    }

    @Test
    public void shouldListRowsWithWarningsWithoutDerivingThemAgain() throws DAOException {
        derivedProcessDAO.save(new DerivedProcess(104, "word", 1234L, List.of(), List.of("search token truncated")));
        derivedProcessDAO.save(new DerivedProcess(105, "word", 1234L, List.of("cannot read meta.xml")));

        // complete rows with warnings are not derived again on every full check ...
        assertEquals(List.of(105), derivedProcessDAO.getIdsOfIncompleteRows(0, 10));
        assertEquals(1, derivedProcessDAO.countIncomplete());
        // ... but when their meta.xml changes, like all complete rows
        assertTrue(derivedProcessDAO.getFingerprints(0, 10).stream().anyMatch(row -> row[0].equals(104)));
        // they are listed for administrators, together with the incomplete rows
        assertEquals(1, derivedProcessDAO.countCompleteWithWarnings());
        List<DerivedProblemRow> listed = derivedProcessDAO.getRowsWithProblems(0, 10);
        assertEquals(List.of(104, 105), listed.stream().map(DerivedProblemRow::id).toList());
        assertEquals("search token truncated", listed.get(0).derivedWarning());
        // pages run across both kinds of problems in the order of the IDs
        assertEquals(List.of(104), derivedProcessDAO.getRowsWithProblems(0, 1).stream().map(DerivedProblemRow::id)
                .toList());
        assertEquals(List.of(105), derivedProcessDAO.getRowsWithProblems(1, 10).stream().map(DerivedProblemRow::id)
                .toList());
    }

    @Test
    public void shouldKeepWarningWhenMarkingRowAsFailed() throws DAOException {
        derivedProcessDAO.save(new DerivedProcess(104, "word", 1234L, List.of(), List.of("search token truncated")));
        derivedProcessDAO.markFailed(Map.of(104, "LockTimeoutException: try again"));

        DerivedProcess row = derivedProcessDAO.getById(104);
        assertEquals(DerivationStatus.FAILED, row.getDerivedStatus());
        assertEquals("search token truncated", row.getDerivedWarning());
        assertEquals(1, derivedProcessDAO.getRowsWithProblems(0, 10).size());
    }

    @Test
    public void shouldIsolateFailingRows() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        List<Process> processes = new ArrayList<>();
        for (String title : List.of("First_Process", "Broken_Process", "Third_Process")) {
            Process process = new Process();
            process.setTitle(title);
            processDAO.save(process);
            processes.add(process);
        }
        Integer brokenId = processes.get(1).getId();
        // a derivation that fails for any chunk containing the broken process
        DerivedDAO<DerivedProcess> dao = new DerivedDAO<>(new ProcessDerivation() {
            @Override
            public List<DerivedProcess> derive(List<Integer> processIds) throws DAOException, InterruptedException {
                if (processIds.contains(brokenId)) {
                    throw new IllegalStateException("broken process");
                }
                return super.derive(processIds);
            }
        });
        try {
            dao.derive(processes.stream().map(Process::getId).toList());
            assertEquals(DerivationStatus.FAILED, dao.getById(brokenId).getDerivedStatus());
            assertEquals("IllegalStateException: broken process", dao.getById(brokenId).getDerivedError());
            // the row derived when the process was saved keeps its data
            assertTrue(dao.getById(brokenId).getTokens().contains("_broken"));
            assertTrue(dao.getById(processes.get(0).getId()).getTokens().contains("_first"));
            assertTrue(dao.getById(processes.get(2).getId()).getTokens().contains("_third"));
            for (Process process : processes) {
                boolean broken = process.getId().equals(brokenId);
                assertEquals(broken, dao.getById(process.getId()).getDerivedStatus() == DerivationStatus.FAILED);
            }
        } finally {
            for (Process process : processes) {
                processDAO.remove(process);
            }
        }
    }

    @Test
    public void shouldMarkRowAsDegradedIfMetadataCannotBeRead() throws DAOException {
        // in this module, the metadata directory is not configured
        Process process = new Process();
        process.setTitle("Without_Metadata");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        try {
            DerivedProcess row = derivedProcessDAO.getById(process.getId());
            assertEquals(DerivationStatus.DEGRADED, row.getDerivedStatus());
            assertTrue(row.getDerivedError().contains("cannot read meta.xml"), row.getDerivedError());
            assertTrue(row.getTokens().contains("_metadata"));
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldWriteTheLatestDataWhenSaveRacesWithBackgroundJob() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Old_Title");
        processDAO.save(process);
        CountDownLatch oldDataRead = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        DerivedDAO<DerivedProcess> slowDAO = slowDerivedDAO(oldDataRead, proceed);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> backgroundJob = executor.submit(() -> {
                slowDAO.derive(List.of(process.getId()));
                return null;
            });
            assertTrue(oldDataRead.await(10, TimeUnit.SECONDS));
            // a user saves a change while the background job is still reading old data
            Future<?> userSave = executor.submit(() -> {
                process.setTitle("New_Title");
                processDAO.save(process);
                return null;
            });
            // the save does not wait for the background job
            userSave.get(10, TimeUnit.SECONDS);
            assertFalse(backgroundJob.isDone());
            proceed.countDown();
            backgroundJob.get(10, TimeUnit.SECONDS);

            String tokens = derivedProcessDAO.getById(process.getId()).getTokens();
            assertTrue(tokens.contains("_new"), tokens);
            assertFalse(tokens.contains("_old"), tokens);
        } finally {
            proceed.countDown();
            executor.shutdownNow();
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldKeepStaleMarkWhenBackgroundJobReadBeforeTheMark() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Marked_Process");
        processDAO.save(process);
        CountDownLatch oldDataRead = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        DerivedDAO<DerivedProcess> slowDAO = slowDerivedDAO(oldDataRead, proceed);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> backgroundJob = executor.submit(() -> {
                slowDAO.derive(List.of(process.getId()));
                return null;
            });
            assertTrue(oldDataRead.await(10, TimeUnit.SECONDS));
            assertEquals(1, derivedProcessDAO.markStale(List.of(process.getId())));
            proceed.countDown();
            backgroundJob.get(10, TimeUnit.SECONDS);

            assertTrue(derivedProcessDAO.getById(process.getId()).isDerivedStale());
        } finally {
            proceed.countDown();
            executor.shutdownNow();
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldNotCreateRemovedRowAgainWhenBackgroundJobReadBeforeTheRemoval() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Removed_Row");
        processDAO.save(process);
        CountDownLatch oldDataRead = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        DerivedDAO<DerivedProcess> slowDAO = slowDerivedDAO(oldDataRead, proceed);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> backgroundJob = executor.submit(() -> {
                slowDAO.derive(List.of(process.getId()));
                return null;
            });
            assertTrue(oldDataRead.await(10, TimeUnit.SECONDS));
            derivedProcessDAO.removeRows(List.of(process.getId()));
            proceed.countDown();
            backgroundJob.get(10, TimeUnit.SECONDS);

            assertNull(derivedProcessDAO.getById(process.getId()));
        } finally {
            proceed.countDown();
            executor.shutdownNow();
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldNotWriteRowsIfInterrupted() throws Exception {
        DerivedDAO<DerivedProcess> interruptedDAO = new DerivedDAO<>(new ProcessDerivation() {
            @Override
            public List<DerivedProcess> derive(List<Integer> processIds) throws InterruptedException {
                throw new InterruptedException();
            }
        });

        assertThrows(InterruptedException.class, () -> interruptedDAO.derive(List.of(101, 105)));

        DerivedProcess existing = derivedProcessDAO.getById(101);
        assertEquals(DerivationStatus.OK, existing.getDerivedStatus());
        assertEquals("_pineseve __evesenip berlin titledocmain_berlin", existing.getTokens());
        assertNull(derivedProcessDAO.getById(105));
    }

    @Test
    public void shouldMarkRowAsStaleIfDerivingAfterSaveIsInterrupted() throws Exception {
        DerivedDAO<DerivedProcess> interruptedDAO = new DerivedDAO<>(new ProcessDerivation() {
            @Override
            public List<DerivedProcess> derive(List<Integer> processIds) throws InterruptedException {
                throw new InterruptedException();
            }
        });

        try {
            interruptedDAO.deriveAfterSave(List.of(101));
            assertTrue(Thread.interrupted(), "the interruption must be kept for the caller");
        } finally {
            Thread.interrupted();
        }

        DerivedProcess row = derivedProcessDAO.getById(101);
        assertEquals(DerivationStatus.OK, row.getDerivedStatus());
        assertTrue(row.isDerivedStale());
        assertEquals("_pineseve __evesenip berlin titledocmain_berlin", row.getTokens());
    }

    /**
     * Returns a DAO that derives like the background job, but waits after
     * reading the source data until it may proceed.
     */
    private static DerivedDAO<DerivedProcess> slowDerivedDAO(CountDownLatch dataRead, CountDownLatch proceed) {
        return new DerivedDAO<>(new ProcessDerivation() {
            @Override
            public List<DerivedProcess> derive(List<Integer> processIds) throws DAOException, InterruptedException {
                List<DerivedProcess> rows = super.derive(processIds);
                dataRead.countDown();
                try {
                    proceed.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return rows;
            }
        });
    }

    @Test
    public void shouldKeepDataWhenMarkingRowsAsFailed() throws DAOException {
        derivedProcessDAO.markFailed(Map.of(101, "LockTimeoutException: try again", 105, "no row yet"));

        DerivedProcess existing = derivedProcessDAO.getById(101);
        assertEquals(DerivationStatus.FAILED, existing.getDerivedStatus());
        assertEquals("LockTimeoutException: try again", existing.getDerivedError());
        assertEquals("_pineseve __evesenip berlin titledocmain_berlin", existing.getTokens());
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("berlin")));

        DerivedProcess created = derivedProcessDAO.getById(105);
        assertEquals(DerivationStatus.FAILED, created.getDerivedStatus());
        assertEquals("___", created.getTokens());
        assertEquals(List.of(101, 105), derivedProcessDAO.getIdsOfIncompleteRows(0, 10));
    }

    @Test
    public void shouldMarkRowAsFailedWhenDerivingAfterSaveFails() throws DAOException {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Saved_Before");
        processDAO.save(process);
        // like a database error while reading the source data
        DerivedDAO<DerivedProcess> failingDAO = new DerivedDAO<>(new ProcessDerivation() {
            @Override
            public List<DerivedProcess> derive(List<Integer> processIds) throws DAOException, InterruptedException {
                throw new DAOException("database not available");
            }
        });
        try {
            failingDAO.deriveAfterSave(List.of(process.getId()));
            DerivedProcess row = derivedProcessDAO.getById(process.getId());
            assertNotNull(row, "The row must not be removed");
            assertEquals(DerivationStatus.FAILED, row.getDerivedStatus());
            assertEquals("DAOException: database not available", row.getDerivedError());
            assertTrue(row.getTokens().contains("_saved"), row.getTokens());
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldCountMissingRows() throws DAOException {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Count_Me");
        processDAO.save(process);
        derivedProcessDAO.removeRows(List.of(101, 102, 103));
        try {
            long missingBefore = derivedProcessDAO.countWithoutRow();
            derivedProcessDAO.removeRows(List.of(process.getId()));
            assertEquals(missingBefore + 1, derivedProcessDAO.countWithoutRow());
            derivedProcessDAO.save(new DerivedProcess(process.getId(), "count_me", null));
            assertEquals(missingBefore, derivedProcessDAO.countWithoutRow());
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldMarkAllRowsAsStaleAndKeepTheirData() throws DAOException {
        // beyond the first chunk of IDs
        derivedProcessDAO.save(new DerivedProcess(25_000, "leipzig", null));
        assertEquals(0, derivedProcessDAO.countStale());

        assertEquals(4, derivedProcessDAO.markAllStale());

        assertEquals(4, derivedProcessDAO.countStale());
        assertEquals(4, derivedProcessDAO.countOutdatedOrStale());
        // stale is independent of the version
        assertEquals(0, derivedProcessDAO.countOutdated());
        assertEquals(List.of(101, 102, 103, 25_000), derivedProcessDAO.getIdsOfStaleRows(0, 10));
        assertEquals("xpineseve berlinx dresden", derivedProcessDAO.getById(102).getTokens());
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("berlin")));
    }

    @Test
    public void shouldMarkGivenRowsAsStaleUntilDerivedAgain() throws DAOException {
        // 999 has no row and is ignored
        assertEquals(2, derivedProcessDAO.markStale(List.of(101, 103, 999)));
        assertEquals(List.of(101, 103), derivedProcessDAO.getIdsOfStaleRows(0, 10));
        assertTrue(derivedProcessDAO.getById(101).isDerivedStale());

        // a newly written row is not stale
        derivedProcessDAO.save(new DerivedProcess(101, "berlin", null));
        assertEquals(List.of(103), derivedProcessDAO.getIdsOfStaleRows(0, 10));

        // a failed row is not stale either: failed rows are retried by every full check
        derivedProcessDAO.markFailed(Map.of(103, "IllegalStateException: broken"));
        assertEquals(0, derivedProcessDAO.countStale());
        assertEquals(DerivationStatus.FAILED, derivedProcessDAO.getById(103).getDerivedStatus());
    }

    /**
     * Returns the HQL condition for a fulltext query on the {@code tokens}
     * column of the derived process rows, with the alias {@code d}.
     */
    private static String fulltextMatchCondition(String query) {
        return FulltextFunctionContributor.getFulltextMatchHql("d.tokens", query);
    }

    /**
     * Returns the IDs of the derived process rows that meet an HQL condition, in
     * ascending order.
     */
    private static List<Integer> findProcessIds(String condition) {
        try (Session session = HibernateUtil.getSession()) {
            return session.createQuery("SELECT d.id FROM DerivedProcess d WHERE " + condition + " ORDER BY d.id",
                Integer.class).list();
        }
    }
}
