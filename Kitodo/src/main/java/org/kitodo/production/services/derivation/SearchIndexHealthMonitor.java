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

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.derivation.ProcessIndexDerivation;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivationRegistry;

/**
 * Updates the health status that is used to generate user messages in case the indexing is incomplete. 
 * Only the derived process data counts, as only it is used by the search. The rows are counted only after
 * derived process rows were changed, never when a page is shown, and changes in quick succession are
 * counted together.
 */
public class SearchIndexHealthMonitor {
    private static final Logger logger = LogManager.getLogger(SearchIndexHealthMonitor.class);

    private static final SearchIndexHealthMonitor instance = new SearchIndexHealthMonitor();

    /**
     * Time to wait after a change, so that the changes that follow it are
     * counted together.
     */
    private static final long COLLECT_CHANGES_MILLIS = 1_000;

    /**
     * Minimum time between the start of two counts, so that a running
     * background job does not count all the time.
     */
    private static final long MIN_INTERVAL_MILLIS = 5_000;

    private volatile SearchIndexHealth currentHealth = SearchIndexHealth.UNKNOWN;

    // the following fields are guarded by this
    private ScheduledExecutorService executor;
    private boolean recountScheduled;
    private long lastRecountStartNanos;

    SearchIndexHealthMonitor() {
    }

    /**
     * Returns the monitor.
     *
     * @return the monitor
     */
    public static SearchIndexHealthMonitor getInstance() {
        return instance;
    }

    /**
     * Starts counting: once now, and again after each change of derived rows.
     */
    public synchronized void start() {
        if (Objects.nonNull(executor)) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "search-index-health");
            thread.setDaemon(true);
            return thread;
        });
        lastRecountStartNanos = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(MIN_INTERVAL_MILLIS);
        DerivationEngine<?> searchEngine = getProcessIndexEngine();
        DerivationRegistry.getDerivations().setDerivationDataChangedListener(engine -> {
            // changes of other derivation data do not affect the search
            if (engine == searchEngine) {
                requestRecount();
            }
        });
        requestRecount();
    }

    /**
     * Stops counting. The last counts are kept.
     */
    public synchronized void stop() {
        if (Objects.isNull(executor)) {
            return;
        }
        DerivationRegistry.getDerivations().setDerivationDataChangedListener(null);
        executor.shutdownNow();
        executor = null;
        recountScheduled = false;
    }

    /**
     * Requests that the rows are counted again. Returns at once; the count runs
     * a little later, together with other changes until then.
     */
    public synchronized void requestRecount() {
        if (Objects.isNull(executor) || recountScheduled) {
            return;
        }
        recountScheduled = true;
        long sinceLastStart = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastRecountStartNanos);
        long delay = Math.max(COLLECT_CHANGES_MILLIS, MIN_INTERVAL_MILLIS - sinceLastStart);
        executor.schedule(this::recount, delay, TimeUnit.MILLISECONDS);
    }

    /**
     * Returns the counts of the last count.
     *
     * @return the counts, or {@link SearchIndexHealth#UNKNOWN} before the first
     *         count
     */
    public SearchIndexHealth getCurrentHealth() {
        return currentHealth;
    }

    private void recount() {
        synchronized (this) {
            // changes from now on need a new count, as this one may not see them
            recountScheduled = false;
            lastRecountStartNanos = System.nanoTime();
        }
        try {
            currentHealth = countProcessRows();
        } catch (DAOException | RuntimeException e) {
            logger.warn("Could not count the derivation data for the search index notice: {}", e.getMessage());
        }
    }

    /**
     * Counts the rows of the derived process data, which the search uses.
     *
     * @return the counts
     * @throws DAOException
     *             if the database cannot be accessed
     */
    static SearchIndexHealth countProcessRows() throws DAOException {
        DerivationEngine<?> engine = getProcessIndexEngine();
        long processCount = engine.countSources();
        long pendingCount = Math.max(0, processCount - engine.countDerived()) + engine.countOutdatedOrStale();
        return new SearchIndexHealth(processCount, pendingCount, engine.countIncomplete());
    }

    private static DerivationEngine<?> getProcessIndexEngine() {
        return DerivationRegistry.getDerivations().getEngineByName(ProcessIndexDerivation.NAME);
    }
}
