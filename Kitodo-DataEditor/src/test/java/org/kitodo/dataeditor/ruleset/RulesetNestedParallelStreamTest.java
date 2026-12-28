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

package org.kitodo.dataeditor.ruleset;

import java.io.File;
import java.util.Collections;
import java.util.Locale.LanguageRange;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.kitodo.api.dataeditor.rulesetmanagement.StructuralElementViewInterface;

/**
 * Tests that preparing a metadata view does not rely on spare ForkJoinPool
 * threads. With concurrent exports the common pool can be saturated, and
 * nested parallel streams then fail with a RejectedExecutionException.
 */
class RulesetNestedParallelStreamTest {

    @Test
    void shouldNotRequireSpareForkJoinPoolThreadsWhenBuildingView() throws Exception {
        RulesetManagement underTest = new RulesetManagement();
        underTest.load(new File("src/test/resources/testAnExtensiveRulesetCanBeLoaded.xml"));
        StructuralElementViewInterface view = underTest.getStructuralElementView("Graphics", "",
            LanguageRange.parse("en"));
        ForkJoinPool pool = new ForkJoinPool(2, ForkJoinPool.defaultForkJoinWorkerThreadFactory, null, false,
                2, 2, 2, null, 1L, TimeUnit.SECONDS);
        try {
            pool.submit(() -> view.getSortedVisibleMetadata(Collections.emptyList(),
                Collections.emptyList())).get();
        } finally {
            pool.shutdownNow();
        }
    }
}
