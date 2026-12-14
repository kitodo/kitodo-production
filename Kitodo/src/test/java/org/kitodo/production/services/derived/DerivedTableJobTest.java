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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.DerivedProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derived.Derivation;

public class DerivedTableJobTest {

    /**
     * Like reading file modification times: ID 2 hangs, like a network drive
     * that does not respond. The other IDs return the fingerprint "new".
     */
    private static final Derivation<DerivedProcess> HANGING_ON_ID_2 = new Derivation<>() {
        @Override
        public Class<DerivedProcess> getBeanClass() {
            return DerivedProcess.class;
        }

        @Override
        public Class<?> getSourceClass() {
            return Process.class;
        }

        @Override
        public int getCurrentVersion() {
            return 1;
        }

        @Override
        public List<DerivedProcess> derive(List<Integer> sourceIds) {
            return List.of();
        }

        @Override
        public DerivedProcess createFailedRow(Integer sourceId, String error) {
            return DerivedProcess.createFailed(sourceId, error);
        }

        @Override
        public Object readCurrentFingerprint(Integer sourceId) {
            if (sourceId == 2) {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return "new";
        }
    };

    @Test
    public void shouldFindChangedFingerprints() throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            FingerprintCheckResult result = DerivedTableJob.findChanged(HANGING_ON_ID_2,
                List.of(new Object[] {1, "old" }, new Object[] {3, "new" }, new Object[] {4, "old" }), executor, 2, 10);
            assertEquals(List.of(1, 4), result.changed().stream().sorted().toList());
            assertFalse(result.timedOut());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void shouldSkipFingerprintsThatTakeTooLong() throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            long start = System.currentTimeMillis();
            // two parts: [1, 2] hangs on ID 2, [3, 4] finishes
            FingerprintCheckResult result = DerivedTableJob.findChanged(HANGING_ON_ID_2,
                List.of(new Object[] {1, "old" }, new Object[] {2, "old" }, new Object[] {3, "old" },
                    new Object[] {4, "new" }),
                executor, 2, 1);
            assertTrue(System.currentTimeMillis() - start < 5_000, "The check must not wait for the hanging part");
            assertTrue(result.timedOut());
            assertEquals(2, result.skipped());
            assertEquals(List.of(3), result.changed());
        } finally {
            executor.shutdownNow();
        }
    }
}
