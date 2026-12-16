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

import org.junit.jupiter.api.Test;

public class DerivationJobContextTest {

    @Test
    public void shouldCountProcessedRowsPerStepAndPerRun() {
        DerivationJobContext context = new DerivationJobContext(100, 100, 1, 10);
        context.setCurrentStep("missing");
        context.addProcessed(5);
        assertEquals(5, context.getStepProcessedCount());

        context.setCurrentStep("changedExternal");
        assertEquals(0, context.getStepProcessedCount(), "A new step must start counting from zero");
        context.addProcessed(2);
        assertEquals(2, context.getStepProcessedCount());
        assertEquals(7, context.getProcessedCount(), "The run must count the rows of all steps");
    }
}
