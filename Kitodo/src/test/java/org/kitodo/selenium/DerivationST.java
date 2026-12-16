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

package org.kitodo.selenium;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kitodo.data.database.beans.DerivationState;
import org.kitodo.data.database.beans.DerivationProcess;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.production.services.derivation.ProcessIndexTestData;
import org.kitodo.selenium.testframework.BaseTestSelenium;
import org.kitodo.selenium.testframework.Pages;

public class DerivationST extends BaseTestSelenium {

    private final DerivationEngine<DerivationProcess> engine = ProcessIndexTestData.getEngine();

    @BeforeEach
    public void login() throws Exception {
        Pages.getLoginPage().goTo().performLoginAsAdmin();
    }

    @AfterEach
    public void logout() throws Exception {
        Pages.getTopNavigation().logout();
    }

    @Test
    public void shouldRebuildAllDerivationProcessData() throws Exception {
        List<Integer> processIds = ServiceManager.getProcessService().getAll().stream().map(Process::getId).toList();
        assertFalse(processIds.isEmpty());
        // the database may store the time without fractions of a second
        Date started = Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS));

        Pages.getSystemPage().goTo().rebuildAllDerivationProcessData();

        await("Wait for all rows to be derived again").pollInterval(1, TimeUnit.SECONDS)
                .atMost(60, TimeUnit.SECONDS).ignoreExceptions()
                .until(() -> allRowsDerivedSince(processIds, started));
        assertEquals(0, engine.countOutdatedOrStale());
        assertEquals(0, engine.countAll().missing());
        await("Wait for the derivation data tab to show the rebuild as complete").pollInterval(1, TimeUnit.SECONDS)
                .atMost(30, TimeUnit.SECONDS).ignoreExceptions()
                .until(() -> Pages.getSystemPage().isDerivationProcessDataShownAsComplete());
    }

    /**
     * Returns whether the rows of all given processes were derived after the
     * given time.
     */
    private boolean allRowsDerivedSince(List<Integer> processIds, Date started) throws DAOException {
        for (Integer processId : processIds) {
            DerivationState state = engine.getState(processId);
            if (Objects.isNull(state) || state.getDerivedAt().before(started)) {
                return false;
            }
        }
        return true;
    }
}
