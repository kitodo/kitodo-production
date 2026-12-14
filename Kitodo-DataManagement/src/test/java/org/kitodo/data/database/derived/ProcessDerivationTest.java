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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.DerivedProcess;
import org.kitodo.data.database.enums.DerivationStatus;

public class ProcessDerivationTest {

    @Test
    public void shouldReadInParallelAndKeepTheOrder() throws Exception {
        CountDownLatch allStarted = new CountDownLatch(4);
        ProcessDerivation derivation = new ProcessDerivation(source -> {
            allStarted.countDown();
            try {
                // only returns if all four rows are computed at the same time
                assertTrue(allStarted.await(10, TimeUnit.SECONDS));
                // finish in reverse order
                Thread.sleep(50L * (5 - source.id()));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return new DerivedProcess(source.id(), "word" + source.id(), null);
        });
        derivation.setIngestOptions(4, 10);

        List<DerivedProcess> rows = derivation.computeRows(createSources(1, 2, 3, 4));

        assertEquals(List.of(1, 2, 3, 4), rows.stream().map(DerivedProcess::getId).toList());
        assertEquals(List.of("word1", "word2", "word3", "word4"), rows.stream().map(DerivedProcess::getTokens)
                .toList());
        assertTrue(rows.stream().allMatch(row -> row.getDerivedStatus() == DerivationStatus.OK));
    }

    @Test
    public void shouldMarkRowsAsFailedIfReadingHangs() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ProcessDerivation derivation = new ProcessDerivation(source -> {
            if (source.id() == 2) {
                // simulates a network drive that does not respond
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new DerivedProcess(source.id(), "word" + source.id(), null);
        });
        derivation.setIngestOptions(2, 1);

        long start = System.nanoTime();
        List<DerivedProcess> rows = derivation.computeRows(createSources(1, 2, 3));
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
        release.countDown();

        assertTrue(seconds < 5, "waited " + seconds + " seconds");
        assertEquals(List.of(1, 2, 3), rows.stream().map(DerivedProcess::getId).toList());
        assertEquals(DerivationStatus.OK, rows.get(0).getDerivedStatus());
        assertEquals(DerivationStatus.FAILED, rows.get(1).getDerivedStatus());
        assertTrue(rows.get(1).getDerivedError().contains("did not finish within 1 seconds"));
        assertEquals(DerivationStatus.OK, rows.get(2).getDerivedStatus());
    }

    @Test
    public void shouldReturnNoRowsIfInterrupted() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ProcessDerivation derivation = new ProcessDerivation(source -> {
            if (source.id() == 2) {
                reading.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new DerivedProcess(source.id(), "word" + source.id(), null);
        });
        derivation.setIngestOptions(2, 60);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<List<DerivedProcess>> rows = executor.submit(() -> derivation.computeRows(createSources(1, 2, 3)));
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
        ProcessDerivation derivation = new ProcessDerivation(source -> {
            if (source.id() == 2) {
                throw new IllegalArgumentException("broken");
            }
            return new DerivedProcess(source.id(), "word" + source.id(), null);
        });

        List<DerivedProcess> rows = derivation.computeRows(createSources(1, 2, 3));

        assertEquals(DerivationStatus.OK, rows.get(0).getDerivedStatus());
        assertEquals(DerivationStatus.FAILED, rows.get(1).getDerivedStatus());
        assertEquals("IllegalArgumentException: broken", rows.get(1).getDerivedError());
        assertEquals(DerivationStatus.OK, rows.get(2).getDerivedStatus());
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
