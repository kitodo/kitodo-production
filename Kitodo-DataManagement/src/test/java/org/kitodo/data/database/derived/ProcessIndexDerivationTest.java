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

package org.kitodo.data.database.derived;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.DerivedProcessIndex;
import org.kitodo.data.database.enums.DerivationStatus;

public class ProcessIndexDerivationTest {

    @Test
    public void shouldReadInParallelAndKeepTheOrder() throws Exception {
        CountDownLatch allStarted = new CountDownLatch(4);
        ProcessIndexDerivation derivation = new ProcessIndexDerivation(source -> {
            allStarted.countDown();
            try {
                // only returns if all four rows are computed at the same time
                assertTrue(allStarted.await(10, TimeUnit.SECONDS));
                // finish in reverse order
                Thread.sleep(50L * (5 - source.id()));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return createResult(source);
        });
        derivation.setMetaXmlReadOptions(4, 10);

        List<DerivationResult<DerivedProcessIndex>> rows = derivation.computeRows(createSources(1, 2, 3, 4));

        assertEquals(List.of(1, 2, 3, 4), rows.stream().map(DerivationResult::getKey).toList());
        assertEquals(List.of("word1", "word2", "word3", "word4"), rows.stream()
                .map(row -> row.getOutput().getTokens()).toList());
        assertTrue(rows.stream().allMatch(row -> row.getStatus() == DerivationStatus.OK));
    }

    @Test
    public void shouldMarkRowsAsFailedIfReadingHangs() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ProcessIndexDerivation derivation = new ProcessIndexDerivation(source -> {
            if (source.id() == 2) {
                // simulates a network drive that does not respond
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return createResult(source);
        });
        derivation.setMetaXmlReadOptions(2, 1);

        long start = System.nanoTime();
        List<DerivationResult<DerivedProcessIndex>> rows = derivation.computeRows(createSources(1, 2, 3));
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
        release.countDown();

        assertTrue(seconds < 5, "waited " + seconds + " seconds");
        assertEquals(List.of(1, 2, 3), rows.stream().map(DerivationResult::getKey).toList());
        assertEquals(DerivationStatus.OK, rows.get(0).getStatus());
        assertEquals(DerivationStatus.FAILED, rows.get(1).getStatus());
        assertTrue(rows.get(1).getError().contains("did not finish within 1 seconds"));
        assertEquals(DerivationStatus.OK, rows.get(2).getStatus());
    }

    @Test
    public void shouldReturnNoRowsIfInterrupted() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ProcessIndexDerivation derivation = new ProcessIndexDerivation(source -> {
            if (source.id() == 2) {
                reading.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return createResult(source);
        });
        derivation.setMetaXmlReadOptions(2, 60);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<List<DerivationResult<DerivedProcessIndex>>> rows = executor.submit(() -> derivation.computeRows(createSources(1, 2, 3)));
            assertTrue(reading.await(10, TimeUnit.SECONDS));
            // like stopping the background service while a file is read
            executor.shutdownNow();

            ExecutionException thrown = assertThrows(ExecutionException.class, () -> rows.get(10, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, thrown.getCause());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void shouldMarkOnlyTheRowAsFailedThatThrows() throws Exception {
        ProcessIndexDerivation derivation = new ProcessIndexDerivation(source -> {
            if (source.id() == 2) {
                throw new IllegalArgumentException("broken");
            }
            return createResult(source);
        });

        List<DerivationResult<DerivedProcessIndex>> rows = derivation.computeRows(createSources(1, 2, 3));

        assertEquals(DerivationStatus.OK, rows.get(0).getStatus());
        assertEquals(DerivationStatus.FAILED, rows.get(1).getStatus());
        assertEquals("IllegalArgumentException: broken", rows.get(1).getError());
        assertEquals(DerivationStatus.OK, rows.get(2).getStatus());
    }

    @Test
    public void shouldFindChangedProcessMetadatas() throws Exception {
        ExternalChangeCheck check = ProcessIndexDerivation.findChangedProcessMetadatas(createStoredMtimes(1L, 2L, null, 2L),
            processId -> processId == 3 ? null : 2L, 2, 10);

        assertEquals(List.of(1), check.changedKeys());
        assertEquals(4, check.checked());
        assertEquals(0, check.skipped());
        assertEquals(4, check.lastKey());
    }

    @Test
    public void shouldSkipProcessMetadatasThatCannotBeAccessed() throws Exception {
        ExternalChangeCheck check = ProcessIndexDerivation.findChangedProcessMetadatas(createStoredMtimes(1L, 2L, null, 2L),
            processId -> {
                if (processId == 1) {
                    return 2L;
                }
                throw new UncheckedIOException(new IOException("drive not available"));
            }, 2, 10);

        assertEquals(List.of(1), check.changedKeys());
        assertEquals(1, check.checked());
        assertEquals(3, check.skipped());
        assertEquals(4, check.lastKey());
    }

    @Test
    public void shouldSkipProcessMetadatasThatTakeTooLongToCheck() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        long start = System.nanoTime();
        // two parts: [1, 2] hangs on ID 2, [3, 4] finishes
        ExternalChangeCheck check = ProcessIndexDerivation.findChangedProcessMetadatas(createStoredMtimes(1L, 1L, 1L, 2L),
            processId -> {
                if (processId == 2) {
                    // simulates a network drive that does not respond
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return 2L;
            }, 2, 1);
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
        release.countDown();

        assertTrue(seconds < 5, "waited " + seconds + " seconds");
        assertEquals(List.of(3), check.changedKeys());
        assertEquals(2, check.checked());
        assertEquals(2, check.skipped());
        assertEquals(4, check.lastKey());
    }

    /**
     * Creates stored modification times for the process IDs 1, 2 and so on.
     */
    private static Map<Integer, Long> createStoredMtimes(Long... mtimes) {
        Map<Integer, Long> stored = new LinkedHashMap<>();
        for (int i = 0; i < mtimes.length; i++) {
            stored.put(i + 1, mtimes[i]);
        }
        return stored;
    }

    /**
     * Creates the complete result of a process, with one token.
     */
    private static DerivationResult<DerivedProcessIndex> createResult(ProcessTokenSource source) {
        return DerivationResult.of(source.id(), new DerivedProcessIndex(source.id(), "word" + source.id(), null),
            List.of(), List.of());
    }

    /**
     * Creates process data with only ID and title, for the given IDs.
     */
    private static List<ProcessTokenSource> createSources(int... ids) {
        List<ProcessTokenSource> sources = new ArrayList<>();
        for (int id : ids) {
            sources.add(new ProcessTokenSource(id, "Title " + id, null, null, List.of(), List.of(), List.of()));
        }
        return sources;
    }
}
