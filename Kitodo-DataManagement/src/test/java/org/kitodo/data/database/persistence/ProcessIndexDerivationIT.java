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
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.StatelessSession;
import org.hibernate.Transaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.DerivationState;
import org.kitodo.data.database.beans.DerivationProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.derivation.DerivationResult;
import org.kitodo.data.database.derivation.ProcessIndexDerivation;
import org.kitodo.data.database.derivation.ProcessTokens;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.fulltext.FulltextFunctionContributor;

/**
 * Tests the derivation of the fulltext search data of processes with the
 * database: the engine with the state table and the table of the tokens, and
 * the fulltext queries on the tokens.
 */
public class ProcessIndexDerivationIT {

    @SuppressWarnings("unchecked")
    private final DerivationEngine<DerivationProcess> engine = (DerivationEngine<DerivationProcess>) DerivationRegistry
            .getDerivations().getEngineByName(ProcessIndexDerivation.NAME);

    @BeforeEach
    public void insertTokens() throws DAOException {
        try (Session session = HibernateUtil.getSession()) {
            session.beginTransaction();
            session.createMutationQuery("DELETE FROM DerivationProcess").executeUpdate();
            session.createMutationQuery("DELETE FROM DerivationState").executeUpdate();
            session.getTransaction().commit();
        }
        storeTokens(101, "_pineseve __evesenip berlin titledocmain_berlin", null);
        storeTokens(102, "xpineseve berlinx dresden", 1234L);
        storeTokens(103, "", null);
    }

    @Test
    public void shouldReportEveryChangeOfRows() throws Exception {
        AtomicInteger changes = new AtomicInteger();
        DerivationRegistry.getDerivations().setDerivationDataChangedListener(changed -> changes.incrementAndGet());
        try {
            storeTokens(104, "hamburg", null);
            assertEquals(1, changes.get(), "writing a row must be reported");
            engine.markStale(List.of(101));
            assertEquals(2, changes.get(), "marking rows as stale must be reported");
            engine.markStale(List.of());
            assertEquals(2, changes.get(), "marking no rows changes nothing");
            engine.removeDerivationData(List.of(104));
            assertEquals(3, changes.get(), "removing rows must be reported");
            engine.markAllStale();
            assertEquals(4, changes.get(), "marking all rows as stale must be reported");
        } finally {
            DerivationRegistry.getDerivations().setDerivationDataChangedListener(null);
        }
    }

    @Test
    public void shouldUpdateExistingRow() throws Exception {
        storeTokens(103, "leipzig", 42L);
        assertEquals("leipzig", getTokens(103));
        DerivationState state = engine.getState(103);
        assertEquals(42L, getMetaXmlMtime(103));
        assertEquals(ProcessIndexDerivation.CURRENT_VERSION, state.getVersion());
        assertNotNull(state.getDerivedAt());
        assertEquals(3, engine.countDerived());
        assertEquals(3, countTokenRows());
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
    public void shouldExcludeTermsFromAllRows() throws Exception {
        // rows derived by ProcessTokens have the token that every row has
        storeTokens(104, "___ leipzig dresden", null);
        storeTokens(105, "___ leipzig", null);
        storeTokens(106, "___", null);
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
                    .createQuery("SELECT d.id FROM DerivationProcess d WHERE fulltext_match(d.tokens, :t)", Integer.class)
                    .setParameter("t", "berlin").list());
        }
    }

    @Test
    public void shouldWorkInEntityJoinWithProcess() throws Exception {
        Process process = new Process();
        process.setTitle("PineSeve_313539383");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        try (Session session = HibernateUtil.getSession()) {
            List<Integer> ids = session
                    .createQuery("SELECT p.id FROM Process p JOIN DerivationProcess d "
                            + "ON d.id = p.id WHERE " + fulltextMatchCondition(ProcessTokens.titleSuffix("9383") + "*"),
                        Integer.class)
                    .list();
            assertEquals(List.of(process.getId()), ids);
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldDeriveOnSaveAndRemoveWithProcess() throws Exception {
        Process process = new Process();
        process.setTitle("Derive_Me");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        Integer id = process.getId();

        assertNotNull(engine.getState(id), "State should be written when the process is saved");
        assertTrue(getTokens(id).contains("_derive"));
        assertTrue(getTokens(id).contains(id.toString()));

        process.setTitle("Renamed_Process");
        processDAO.save(process);
        assertTrue(getTokens(id).contains("_renamed"));
        assertTrue(!getTokens(id).contains("_derive"));

        processDAO.remove(process);
        assertNull(getTokens(id), "Row should be removed with the process");
        assertNull(engine.getState(id), "State should be removed with the process");
    }

    @Test
    public void shouldFindProcessesWithoutRow() throws Exception {
        Process process = new Process();
        process.setTitle("Without_Row");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        try {
            engine.removeDerivationData(List.of(process.getId()));
            assertEquals(List.of(process.getId()), engine.getMissingKeys(0, 10));
            assertEquals(List.of(), engine.getMissingKeys(process.getId(), 10));

            engine.derive(List.of(process.getId()));
            assertEquals(List.of(), engine.getMissingKeys(0, 10));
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
                        storeTokens(id, "writer" + writer, null);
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
        assertEquals(53, engine.countDerived());
        assertEquals(53, countTokenRows());
        assertTrue(getTokens(1050).startsWith("writer"));
    }

    @Test
    public void shouldReturnStoredModificationTimes() throws Exception {
        Map<Integer, Long> stored = new ProcessIndexDerivation().getStoredMetaXmlMtimes(101, 10);
        assertEquals(List.of(102, 103), List.copyOf(stored.keySet()));
        assertEquals(1234L, stored.get(102));
        assertNull(stored.get(103));
        assertEquals(List.of(), engine.getOutdatedKeys(0, 10));
    }

    @Test
    public void shouldStoreAndFindFailedRows() throws Exception {
        engine.storeResult(DerivationResult.failed(104, "IllegalStateException: broken"));
        assertEquals(List.of(104), engine.getIncompleteKeys(0, 10));
        assertEquals(3, engine.countAll().ok());
        assertEquals(1, engine.countAll().failed());
        // failed rows are tried again anyway, so their meta.xml files are not checked
        assertFalse(new ProcessIndexDerivation().getStoredMetaXmlMtimes(0, 10).containsKey(104));
        assertEquals("IllegalStateException: broken", engine.getState(104).getError());
        assertEquals("___", getTokens(104), "should only have the token that every row has");
    }

    @Test
    public void shouldFindDegradedRowsAsIncomplete() throws Exception {
        storeTokens(104, "word", 1234L, List.of("cannot read meta.xml"), List.of());
        assertEquals(List.of(104), engine.getIncompleteKeys(0, 10));
        List<DerivationState> incomplete = engine.getProblems(0, 10);
        assertEquals(List.of(104), incomplete.stream().map(DerivationState::getSourceId).toList());
        assertEquals(DerivationStatus.DEGRADED, incomplete.get(0).getStatus());
        assertEquals("cannot read meta.xml", incomplete.get(0).getError());
        assertNull(incomplete.get(0).getWarning());
        assertEquals(1, engine.countIncomplete());
        assertEquals(0, engine.countAll().warned());
        assertEquals(List.of(), engine.getProblems(1, 10));
        // degraded rows are derived again anyway, so their meta.xml files are not checked
        assertFalse(new ProcessIndexDerivation().getStoredMetaXmlMtimes(0, 10).containsKey(104));
    }

    @Test
    public void shouldListRowsWithWarningsWithoutDerivingThemAgain() throws Exception {
        storeTokens(104, "word", 1234L, List.of(), List.of("search token truncated"));
        storeTokens(105, "word", 1234L, List.of("cannot read meta.xml"), List.of());

        // complete rows with warnings are not derived again on every full check ...
        assertEquals(List.of(105), engine.getIncompleteKeys(0, 10));
        assertEquals(1, engine.countIncomplete());
        // ... but when their meta.xml changes, like all complete rows
        assertTrue(new ProcessIndexDerivation().getStoredMetaXmlMtimes(0, 10).containsKey(104));
        // they are listed for administrators, together with the incomplete rows
        assertEquals(1, engine.countAll().warned());
        List<DerivationState> listed = engine.getProblems(0, 10);
        assertEquals(List.of(104, 105), listed.stream().map(DerivationState::getSourceId).toList());
        assertEquals("search token truncated", listed.get(0).getWarning());
        // pages run across both kinds of problems in the order of the IDs
        assertEquals(List.of(104), engine.getProblems(0, 1).stream().map(DerivationState::getSourceId)
                .toList());
        assertEquals(List.of(105), engine.getProblems(1, 10).stream().map(DerivationState::getSourceId)
                .toList());
    }

    @Test
    public void shouldKeepWarningWhenMarkingRowAsFailed() throws Exception {
        storeTokens(104, "word", 1234L, List.of(), List.of("search token truncated"));
        engine.markFailed(Map.of(104, "LockTimeoutException: try again"));

        DerivationState state = engine.getState(104);
        assertEquals(DerivationStatus.FAILED, state.getStatus());
        assertEquals("search token truncated", state.getWarning());
        assertEquals(1234L, getMetaXmlMtime(104));
        assertEquals("word", getTokens(104));
        assertEquals(1, engine.getProblems(0, 10).size());
    }

    @Test
    public void shouldSaveUninitializedDetachedProxy() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Proxy_Process");
        processDAO.save(process);
        try {
            Process proxy;
            try (Session session = HibernateUtil.getSession()) {
                proxy = session.getReference(Process.class, process.getId());
            }
            assertFalse(Hibernate.isInitialized(proxy));

            // what removing a bean asks for
            assertEquals(Process.class, DerivationChangeDetector.getEntityClassWithoutInitializing(proxy));
            assertFalse(Hibernate.isInitialized(proxy), "the proxy must not be initialized to get its class");
            processDAO.save(proxy);
            assertTrue(getTokens(process.getId()).contains("_proxy"));
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldIsolateRowsThatCannotBeStored() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        List<Process> processes = new ArrayList<>();
        for (String title : List.of("First_Process", "Unstorable_Process", "Third_Process")) {
            Process process = new Process();
            process.setTitle(title);
            processDAO.save(process);
            processes.add(process);
        }
        Integer unstorableId = processes.get(1).getId();
        engine.removeDerivationData(List.of(processes.get(0).getId(), processes.get(2).getId()));
        // a storage that rejects the new row of one process, like a database that it is too large for
        DerivationEngine<DerivationProcess> rejecting = createEngine(new ProcessIndexDerivation() {
            @Override
            public void storeOutputs(List<DerivationResult<DerivationProcess>> results, StatelessSession session) {
                if (results.stream().anyMatch(result -> result.getKey().equals(unstorableId) && !result.isFailed())) {
                    throw new IllegalStateException("row too large");
                }
                super.storeOutputs(results, session);
            }
        });
        try {
            rejecting.derive(processes.stream().map(Process::getId).toList());

            DerivationState unstorable = engine.getState(unstorableId);
            assertEquals(DerivationStatus.FAILED, unstorable.getStatus());
            assertEquals("cannot store derivation data: IllegalStateException: row too large", unstorable.getError());
            // the row derived when the process was saved keeps its data
            assertTrue(getTokens(unstorableId).contains("_unstorable"));
            // the other processes of the chunk are stored; in this module they are degraded, as the
            // metadata directory is not configured
            assertEquals(DerivationStatus.DEGRADED, engine.getState(processes.get(0).getId()).getStatus());
            assertTrue(getTokens(processes.get(0).getId()).contains("_first"));
            assertEquals(DerivationStatus.DEGRADED, engine.getState(processes.get(2).getId()).getStatus());
            assertTrue(getTokens(processes.get(2).getId()).contains("_third"));
        } finally {
            for (Process process : processes) {
                processDAO.remove(process);
            }
        }
    }

    @Test
    public void shouldSkipProcessRemovedWhileItWasDerived() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        List<Process> processes = new ArrayList<>();
        for (String title : List.of("First_Process", "Removed_Process", "Third_Process")) {
            Process process = new Process();
            process.setTitle(title);
            processDAO.save(process);
            processes.add(process);
        }
        List<Integer> processIds = processes.stream().map(Process::getId).toList();
        Integer removedId = processIds.get(1);
        engine.removeDerivationData(processIds);
        // removes one process after the processes have been read, and rejects rows of processes that
        // do not exist, like the foreign key of the table does
        DerivationEngine<DerivationProcess> racing = createEngine(new ProcessIndexDerivation() {
            @Override
            public List<DerivationResult<DerivationProcess>> derive(List<Integer> keys)
                    throws DAOException, InterruptedException {
                List<DerivationResult<DerivationProcess>> results = super.derive(keys);
                if (keys.size() > 1) {
                    processDAO.remove(processes.get(1));
                }
                return results;
            }

            @Override
            public void storeOutputs(List<DerivationResult<DerivationProcess>> results, StatelessSession session) {
                for (DerivationResult<DerivationProcess> result : results) {
                    if (session.createQuery("SELECT p.id FROM Process p WHERE p.id = :id", Integer.class)
                            .setParameter("id", result.getKey()).list().isEmpty()) {
                        throw new IllegalStateException("foreign key constraint fails");
                    }
                }
                super.storeOutputs(results, session);
            }
        });
        try {
            racing.derive(processIds);

            assertNull(engine.getState(removedId), "a removed process must not get a state");
            assertNull(getTokens(removedId), "a removed process must not get a row");
            assertTrue(getTokens(processIds.get(0)).contains("_first"));
            assertTrue(getTokens(processIds.get(2)).contains("_third"));

            // marking the removed process as failed is skipped as well
            racing.markFailed(Map.of(removedId, "derived too late"));
            assertNull(engine.getState(removedId));
        } finally {
            processDAO.remove(processes.get(0));
            processDAO.remove(processes.get(2));
        }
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
        DerivationEngine<DerivationProcess> failing = createEngine(new ProcessIndexDerivation() {
            @Override
            public List<DerivationResult<DerivationProcess>> derive(List<Integer> processIds)
                    throws DAOException, InterruptedException {
                if (processIds.contains(brokenId)) {
                    throw new IllegalStateException("broken process");
                }
                return super.derive(processIds);
            }
        });
        try {
            failing.derive(processes.stream().map(Process::getId).toList());
            assertEquals(DerivationStatus.FAILED, engine.getState(brokenId).getStatus());
            assertEquals("IllegalStateException: broken process", engine.getState(brokenId).getError());
            // the row derived when the process was saved keeps its data
            assertTrue(getTokens(brokenId).contains("_broken"));
            assertTrue(getTokens(processes.get(0).getId()).contains("_first"));
            assertTrue(getTokens(processes.get(2).getId()).contains("_third"));
            for (Process process : processes) {
                boolean broken = process.getId().equals(brokenId);
                assertEquals(broken, engine.getState(process.getId()).getStatus() == DerivationStatus.FAILED);
            }
        } finally {
            for (Process process : processes) {
                processDAO.remove(process);
            }
        }
    }

    @Test
    public void shouldMarkRowAsDegradedIfMetadataCannotBeRead() throws Exception {
        // in this module, the metadata directory is not configured
        Process process = new Process();
        process.setTitle("Without_Metadata");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        try {
            DerivationState state = engine.getState(process.getId());
            assertEquals(DerivationStatus.DEGRADED, state.getStatus());
            assertTrue(state.getError().contains("cannot read meta.xml"), state.getError());
            assertTrue(getTokens(process.getId()).contains("_metadata"));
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
        DerivationEngine<DerivationProcess> slowEngine = createSlowEngine(oldDataRead, proceed);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> backgroundJob = executor.submit(() -> {
                slowEngine.derive(List.of(process.getId()));
                return null;
            });
            assertTrue(oldDataRead.await(10, TimeUnit.SECONDS));
            // a user saves a change while the background job is still reading old data
            Future<?> userSave = executor.submit(() -> {
                process.setTitle("New_Title");
                processDAO.save(process);
                // the save derives with the engine of the application; here, the engine of the
                // background job must do it, as the writes are ordered per engine
                slowEngine.deriveAfterSave(List.of(process.getId()));
                return null;
            });
            // the save does not wait for the background job
            userSave.get(10, TimeUnit.SECONDS);
            assertFalse(backgroundJob.isDone());
            proceed.countDown();
            backgroundJob.get(10, TimeUnit.SECONDS);

            String tokens = getTokens(process.getId());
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
        DerivationEngine<DerivationProcess> slowEngine = createSlowEngine(oldDataRead, proceed);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> backgroundJob = executor.submit(() -> {
                slowEngine.derive(List.of(process.getId()));
                return null;
            });
            assertTrue(oldDataRead.await(10, TimeUnit.SECONDS));
            assertEquals(1, slowEngine.markStale(List.of(process.getId())));
            proceed.countDown();
            backgroundJob.get(10, TimeUnit.SECONDS);

            assertTrue(engine.getState(process.getId()).isStale());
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
        DerivationEngine<DerivationProcess> slowEngine = createSlowEngine(oldDataRead, proceed);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> backgroundJob = executor.submit(() -> {
                slowEngine.derive(List.of(process.getId()));
                return null;
            });
            assertTrue(oldDataRead.await(10, TimeUnit.SECONDS));
            slowEngine.removeDerivationData(List.of(process.getId()));
            proceed.countDown();
            backgroundJob.get(10, TimeUnit.SECONDS);

            assertNull(engine.getState(process.getId()));
            assertNull(getTokens(process.getId()));
        } finally {
            proceed.countDown();
            executor.shutdownNow();
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldNotWriteRowsIfInterrupted() throws Exception {
        DerivationEngine<DerivationProcess> interrupted = createEngine(new ProcessIndexDerivation() {
            @Override
            public List<DerivationResult<DerivationProcess>> derive(List<Integer> processIds)
                    throws InterruptedException {
                throw new InterruptedException();
            }
        });

        assertThrows(InterruptedException.class, () -> interrupted.derive(List.of(101, 105)));

        assertEquals(DerivationStatus.OK, engine.getState(101).getStatus());
        assertEquals("_pineseve __evesenip berlin titledocmain_berlin", getTokens(101));
        assertNull(engine.getState(105));
        assertNull(getTokens(105));
    }

    @Test
    public void shouldMarkRowAsStaleIfDerivingAfterSaveIsInterrupted() throws Exception {
        DerivationEngine<DerivationProcess> interrupted = createEngine(new ProcessIndexDerivation() {
            @Override
            public List<DerivationResult<DerivationProcess>> derive(List<Integer> processIds)
                    throws InterruptedException {
                throw new InterruptedException();
            }
        });

        try {
            interrupted.deriveAfterSave(List.of(101));
            assertTrue(Thread.interrupted(), "the interruption must be kept for the caller");
        } finally {
            Thread.interrupted();
        }

        assertEquals(DerivationStatus.OK, engine.getState(101).getStatus());
        assertTrue(engine.getState(101).isStale());
        assertEquals("_pineseve __evesenip berlin titledocmain_berlin", getTokens(101));
    }

    /**
     * Returns an engine that derives like the background job, but the first
     * time waits after reading the source data until it may proceed.
     */
    private static DerivationEngine<DerivationProcess> createSlowEngine(CountDownLatch dataRead,
            CountDownLatch proceed) {
        AtomicBoolean first = new AtomicBoolean(true);
        return createEngine(new ProcessIndexDerivation() {
            @Override
            public List<DerivationResult<DerivationProcess>> derive(List<Integer> processIds)
                    throws DAOException, InterruptedException {
                List<DerivationResult<DerivationProcess>> results = super.derive(processIds);
                if (first.getAndSet(false)) {
                    dataRead.countDown();
                    try {
                        proceed.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return results;
            }
        });
    }

    /**
     * Returns another engine for the fulltext search data, with its states in
     * the database like the engine of the application.
     */
    private static DerivationEngine<DerivationProcess> createEngine(ProcessIndexDerivation derivation) {
        return new DerivationEngine<>(derivation, changed -> { });
    }

    @Test
    public void shouldKeepDataWhenMarkingRowsAsFailed() throws Exception {
        engine.markFailed(Map.of(101, "LockTimeoutException: try again", 105, "no row yet"));

        DerivationState existing = engine.getState(101);
        assertEquals(DerivationStatus.FAILED, existing.getStatus());
        assertEquals("LockTimeoutException: try again", existing.getError());
        assertEquals("_pineseve __evesenip berlin titledocmain_berlin", getTokens(101));
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("berlin")));

        assertEquals(DerivationStatus.FAILED, engine.getState(105).getStatus());
        assertEquals("___", getTokens(105));
        assertEquals(List.of(101, 105), engine.getIncompleteKeys(0, 10));
    }

    @Test
    public void shouldMarkRowAsFailedWhenDerivingAfterSaveFails() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Saved_Before");
        processDAO.save(process);
        // like a database error while reading the source data
        DerivationEngine<DerivationProcess> failing = createEngine(new ProcessIndexDerivation() {
            @Override
            public List<DerivationResult<DerivationProcess>> derive(List<Integer> processIds)
                    throws DAOException {
                throw new DAOException("database not available");
            }
        });
        try {
            failing.deriveAfterSave(List.of(process.getId()));
            DerivationState state = engine.getState(process.getId());
            assertNotNull(state, "The state must not be removed");
            assertEquals(DerivationStatus.FAILED, state.getStatus());
            assertEquals("DAOException: database not available", state.getError());
            assertTrue(getTokens(process.getId()).contains("_saved"), getTokens(process.getId()));
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldCountMissingRows() throws Exception {
        ProcessDAO processDAO = new ProcessDAO();
        Process process = new Process();
        process.setTitle("Count_Me");
        processDAO.save(process);
        engine.removeDerivationData(List.of(101, 102, 103));
        try {
            long missingBefore = engine.countAll().missing();
            engine.removeDerivationData(List.of(process.getId()));
            assertEquals(missingBefore + 1, engine.countAll().missing());
            storeTokens(process.getId(), "count_me", null);
            assertEquals(missingBefore, engine.countAll().missing());
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldMarkAllRowsAsStaleAndKeepTheirData() throws Exception {
        // beyond the first chunk of IDs
        storeTokens(25_000, "leipzig", null);
        assertEquals(0, engine.countAll().stale());

        assertEquals(4, engine.markAllStale());

        assertEquals(4, engine.countAll().stale());
        assertEquals(4, engine.countOutdatedOrStale());
        // stale is independent of the version
        assertEquals(0, engine.countAll().outdated());
        assertEquals(List.of(101, 102, 103, 25_000), engine.getStaleKeys(0, 10));
        assertEquals("xpineseve berlinx dresden", getTokens(102));
        assertEquals(List.of(101), findProcessIds(fulltextMatchCondition("berlin")));
    }

    @Test
    public void shouldMarkGivenRowsAsStaleUntilDerivedAgain() throws Exception {
        // 999 has no row and is ignored
        assertEquals(2, engine.markStale(List.of(101, 103, 999)));
        assertEquals(List.of(101, 103), engine.getStaleKeys(0, 10));
        assertTrue(engine.getState(101).isStale());

        // a newly written row is not stale
        storeTokens(101, "berlin", null);
        assertEquals(List.of(103), engine.getStaleKeys(0, 10));

        // a failed row is not stale either: failed rows are retried by every full check
        engine.markFailed(Map.of(103, "IllegalStateException: broken"));
        assertEquals(0, engine.countAll().stale());
        assertEquals(DerivationStatus.FAILED, engine.getState(103).getStatus());
    }

    @Test
    public void shouldFindAndRemoveDataOfRemovedProcesses() throws Exception {
        // the rows of the test have no processes
        assertEquals(List.of(101, 102, 103), engine.getOrphanedKeys(0, 10));
        assertEquals(List.of(102), engine.getOrphanedKeys(101, 1));

        Process process = new Process();
        process.setTitle("Existing_Process");
        ProcessDAO processDAO = new ProcessDAO();
        processDAO.save(process);
        try {
            assertFalse(engine.getOrphanedKeys(0, 10).contains(process.getId()));
            engine.removeDerivationData(engine.getOrphanedKeys(0, 10));
            assertEquals(List.of(), engine.getOrphanedKeys(0, 10));
            assertEquals(1, countTokenRows());
            assertNotNull(engine.getState(process.getId()));
        } finally {
            processDAO.remove(process);
        }
    }

    @Test
    public void shouldFindProcessesWhoseTokensWereLost() throws Exception {
        assertFalse(engine.hasLostOutputs());

        // like restoring a backup without the table of the tokens
        try (Session session = HibernateUtil.getSession()) {
            session.beginTransaction();
            session.createMutationQuery("DELETE FROM DerivationProcess d WHERE d.id IN (101, 103)").executeUpdate();
            session.getTransaction().commit();
        }

        assertTrue(engine.hasLostOutputs());
        assertEquals(3, engine.countDerived());
        assertEquals(List.of(101, 103), engine.getKeysWithLostOutput(0, 10));
        assertEquals(List.of(103), engine.getKeysWithLostOutput(101, 10));

        // the other way round, a lost state table makes the processes missing, which is found anyway
        storeTokens(101, "berlin", null);
        storeTokens(103, "", null);
        assertFalse(engine.hasLostOutputs());
    }

    @Test
    public void shouldKeepDerivationDataOfOtherDerivationsApart() throws Exception {
        long derivedBefore = engine.countDerived();
        int otherDerivationId = 99;
        try (StatelessSession session = HibernateUtil.openStatelessSession()) {
            Transaction transaction = session.beginTransaction();
            session.insert(new DerivationState(otherDerivationId, 0, DerivationResult.failed(104, "other")));
            transaction.commit();
        }
        assertEquals(derivedBefore, engine.countDerived());
        assertNull(engine.getState(104));
        assertEquals(0, engine.markStale(List.of(104)));
        assertEquals(0, engine.countAll().outdated());
        assertTrue(engine.getProblems(0, 10).stream().noneMatch(problem -> problem.getSourceId().equals(104)));
        assertEquals(List.of(), engine.getIncompleteKeys(0, 10));
    }

    /**
     * Stores tokens as the fulltext search data of a process, complete and
     * without warnings.
     */
    private void storeTokens(Integer processId, String tokens, Long metaXmlMtime) throws DAOException {
        storeTokens(processId, tokens, metaXmlMtime, List.of(), List.of());
    }

    /**
     * Stores tokens as the fulltext search data of a process, with the errors
     * and warnings found while deriving them.
     */
    private void storeTokens(Integer processId, String tokens, Long metaXmlMtime, List<String> errors,
            List<String> warnings) throws DAOException {
        engine.storeResult(DerivationResult.of(processId, new DerivationProcess(processId, tokens, metaXmlMtime),
            errors, warnings));
    }

    /**
     * Returns the stored tokens of a process, or {@code null} if it has no
     * fulltext search data.
     */
    private static String getTokens(Integer processId) {
        try (Session session = HibernateUtil.getSession()) {
            DerivationProcess row = session.get(DerivationProcess.class, processId);
            return Objects.nonNull(row) ? row.getTokens() : null;
        }
    }

    /**
     * Returns the stored modification time of the meta.xml file of a process.
     */
    private static Long getMetaXmlMtime(Integer processId) {
        try (Session session = HibernateUtil.getSession()) {
            return session.get(DerivationProcess.class, processId).getMetaXmlMtime();
        }
    }

    /**
     * Counts the rows of the table with the fulltext search data.
     */
    private static long countTokenRows() {
        try (Session session = HibernateUtil.getSession()) {
            return session.createQuery("SELECT COUNT(*) FROM DerivationProcess", Long.class).getSingleResult();
        }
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
            return session.createQuery("SELECT d.id FROM DerivationProcess d WHERE " + condition + " ORDER BY d.id",
                Integer.class).list();
        }
    }
}
