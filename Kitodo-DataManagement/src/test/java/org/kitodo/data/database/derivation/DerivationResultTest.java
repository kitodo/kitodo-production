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

package org.kitodo.data.database.derivation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.kitodo.data.database.enums.DerivationStatus;

public class DerivationResultTest {

    @Test
    public void shouldBeOkWithoutProblems() {
        DerivationResult<String> result = DerivationResult.of(1, "output", List.of(), List.of());
        assertEquals(DerivationStatus.OK, result.getStatus());
        assertFalse(result.isFailed());
        assertNull(result.getError());
        assertEquals("output", result.getOutput());
    }

    @Test
    public void shouldBeDegradedWithErrors() {
        DerivationResult<String> result = DerivationResult.of(1, "output",
            List.of("cannot read meta.xml", "cannot read ruleset"), List.of());
        assertEquals(DerivationStatus.DEGRADED, result.getStatus());
        assertEquals("cannot read meta.xml\ncannot read ruleset", result.getError());
        assertNull(result.getWarning());
        assertEquals("output", result.getOutput());
    }

    @Test
    public void shouldBeOkWithWarnings() {
        DerivationResult<String> result = DerivationResult.of(1, "output", List.of(),
            List.of("no meta.xml file", "token truncated"));
        assertEquals(DerivationStatus.OK, result.getStatus());
        assertNull(result.getError());
        assertEquals("no meta.xml file\ntoken truncated", result.getWarning());
    }

    @Test
    public void shouldBeFailedWithoutOutput() {
        DerivationResult<String> result = DerivationResult.failed(1, "IllegalStateException: broken");
        assertEquals(DerivationStatus.FAILED, result.getStatus());
        assertTrue(result.isFailed());
        assertEquals("IllegalStateException: broken", result.getError());
        assertNull(result.getOutput());
    }

    @Test
    public void shouldTruncateLongMessages() {
        String error = DerivationResult.formatMessages(List.of("x".repeat(600), "y".repeat(600)));
        assertEquals(DerivationResult.MAX_MESSAGE_LENGTH, error.length());
        assertTrue(error.endsWith("\u2026"));
        assertNull(DerivationResult.formatMessages(Collections.emptyList()));
        assertEquals(DerivationResult.MAX_MESSAGE_LENGTH,
            DerivationResult.failed(1, "z".repeat(2000)).getError().length());
    }

    @Test
    public void shouldDescribeExceptions() {
        assertEquals("IllegalStateException: broken",
            DerivationResult.describeException(new IllegalStateException("broken")));
        assertEquals("IllegalStateException", DerivationResult.describeException(new IllegalStateException()));
    }
}
