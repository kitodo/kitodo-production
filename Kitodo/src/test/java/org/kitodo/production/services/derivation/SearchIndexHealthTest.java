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

import org.junit.jupiter.api.Test;

public class SearchIndexHealthTest {

    @Test
    public void shouldTellNothingIfEverythingIsCurrent() {
        SearchIndexHealth health = new SearchIndexHealth(1000, 0, 0);
        assertFalse(health.hasErrors());
        assertFalse(health.isUpdating());
        assertEquals(100, health.getCurrentPercent());
    }

    @Test
    public void shouldTellAboutASingleError() {
        assertTrue(new SearchIndexHealth(1000, 0, 1).hasErrors());
    }

    @Test
    public void shouldNotReachHundredPercentWhileRowsArePending() {
        SearchIndexHealth health = new SearchIndexHealth(1000, 1, 0);
        assertTrue(health.isUpdating());
        assertEquals(99, health.getCurrentPercent());
    }

    @Test
    public void shouldRoundThePercentageDown() {
        assertEquals(63, new SearchIndexHealth(1000, 365, 0).getCurrentPercent());
        assertEquals(0, new SearchIndexHealth(1000, 1000, 0).getCurrentPercent());
    }

    @Test
    public void shouldTellNothingWithoutSourceRows() {
        assertFalse(SearchIndexHealth.UNKNOWN.isUpdating());
        assertFalse(SearchIndexHealth.UNKNOWN.hasErrors());
    }
}
