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

package org.kitodo.data.database.beans;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.kitodo.data.database.enums.DerivationStatus;

public class DerivedBeanTest {

    @Test
    public void shouldBeOkWithoutProblems() {
        DerivedProcess row = new DerivedProcess(1, "tokens", null, Collections.emptyList());
        assertEquals(DerivationStatus.OK, row.getDerivedStatus());
        assertNull(row.getDerivedError());
        assertEquals(DerivedProcess.CURRENT_VERSION, row.getDerivedVersion());
    }

    @Test
    public void shouldBeDegradedWithErrors() {
        DerivedProcess row = new DerivedProcess(1, "tokens", null, List.of("cannot read meta.xml", "cannot read ruleset"));
        assertEquals(DerivationStatus.DEGRADED, row.getDerivedStatus());
        assertEquals("cannot read meta.xml\ncannot read ruleset", row.getDerivedError());
        assertNull(row.getDerivedWarning());
    }

    @Test
    public void shouldBeOkWithWarnings() {
        DerivedProcess row = new DerivedProcess(1, "tokens", null, Collections.emptyList(),
                List.of("no meta.xml file", "token truncated"));
        assertEquals(DerivationStatus.OK, row.getDerivedStatus());
        assertNull(row.getDerivedError());
        assertEquals("no meta.xml file\ntoken truncated", row.getDerivedWarning());
    }

    @Test
    public void shouldBeFailedWithoutData() {
        DerivedProcess row = DerivedProcess.createFailed(1, "IllegalStateException: broken");
        assertEquals(DerivationStatus.FAILED, row.getDerivedStatus());
        assertEquals("IllegalStateException: broken", row.getDerivedError());
        assertEquals("___", row.getTokens(), "should only have the token that every row has");
        assertNull(row.getMetaXmlMtime());
    }

    @Test
    public void shouldTruncateLongMessages() {
        String error = DerivedBean.formatMessages(List.of("x".repeat(600), "y".repeat(600)));
        assertEquals(DerivedBean.MAX_MESSAGE_LENGTH, error.length());
        assertTrue(error.endsWith("…"));
        assertNull(DerivedBean.formatMessages(Collections.emptyList()));
    }
}
