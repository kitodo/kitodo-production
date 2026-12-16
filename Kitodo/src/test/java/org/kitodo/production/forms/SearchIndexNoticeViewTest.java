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

package org.kitodo.production.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.kitodo.production.services.derivation.SearchIndexHealth;

public class SearchIndexNoticeViewTest {

    @Test
    public void shouldTellNothingIfEverythingIsCurrent() {
        assertEquals(Optional.empty(), SearchIndexNoticeView.formatNotice(new SearchIndexHealth(1000, 0, 0),
            Locale.ENGLISH));
    }

    @Test
    public void shouldTellAboutErrorsInSingularAndPlural() {
        assertTrue(SearchIndexNoticeView.formatNotice(new SearchIndexHealth(1000, 0, 1), Locale.ENGLISH).orElseThrow()
                .startsWith("1 process could not be fully indexed."));
        assertTrue(SearchIndexNoticeView.formatNotice(new SearchIndexHealth(1000, 0, 3), Locale.ENGLISH).orElseThrow()
                .startsWith("3 processes could not be fully indexed."));
    }

    @Test
    public void shouldTellHowCurrentTheIndexIs() {
        assertEquals("The search index is being updated (63% current). Search results may be incomplete.",
            SearchIndexNoticeView.formatNotice(new SearchIndexHealth(1000, 365, 0), Locale.ENGLISH).orElseThrow());
    }

    @Test
    public void shouldTellAboutErrorsBeforeTheUpdate() {
        assertTrue(SearchIndexNoticeView.formatNotice(new SearchIndexHealth(1000, 365, 2), Locale.ENGLISH)
                .orElseThrow().startsWith("2 processes could not be fully indexed."));
    }
}
