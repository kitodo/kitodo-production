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

import java.io.Serializable;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;

import jakarta.faces.view.ViewScoped;
import jakarta.inject.Named;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derivation.DerivationCounts;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.derivation.ProcessTokens;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.production.helper.Helper;
import org.kitodo.production.helper.LocaleHelper;
import org.kitodo.production.model.LazyDerivationProblemModel;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.production.services.derivation.BufferPoolCheck;
import org.kitodo.production.services.derivation.DerivationEngineJob;
import org.kitodo.production.services.derivation.DerivationJob;
import org.kitodo.production.services.derivation.DerivationJobContext;
import org.kitodo.production.services.derivation.DerivationJobStatus;
import org.kitodo.production.services.derivation.DerivationRunRequest;
import org.kitodo.production.services.derivation.DerivationScope;
import org.kitodo.production.services.derivation.DerivationService;
import org.kitodo.production.services.derivation.DerivationServicePhase;
import org.kitodo.production.services.derivation.DerivationSpeed;

/**
 * Backing bean of the tab that shows the state of the derivation data, such as the
 * search data of the processes, and lets administrators check or rebuild it.
 *
 * <p>
 * The row counts are read from the database when the tab is opened and when the
 * user refreshes them, as counting can take a moment on large tables. The state
 * of the background service is cheap to read and is polled.
 */
@Named("DerivationForm")
@ViewScoped
public class DerivationForm implements Serializable {
    private static final Logger logger = LogManager.getLogger(DerivationForm.class);

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    /**
     * While a job runs, the counts are read again at most this often, so that the
     * progress bars move without loading the database too much.
     */
    private static final long COUNT_INTERVAL_SECONDS = 10;
    private static final String CHANGED_EXTERNAL_STEP = "changedExternal";
    private static final String OPTIMIZE_STEP = "optimizeOutputs";

    private List<DerivationFormRow> jobTableRows;
    private String bufferPoolWarning = "";
    private String stopwordWarning = "";
    private String minTokenSizeWarning = "";
    private long lastRefreshNanos;
    private boolean wasBusy;

    /**
     * Returns the rows of the derivation data table on the system page, one per
     * background job. The counts are read on first access.
     *
     * @return the rows
     */
    public List<DerivationFormRow> getRows() {
        if (Objects.isNull(jobTableRows)) {
            refreshRows();
        }
        return jobTableRows;
    }

    /**
     * Reads the numbers of derived rows per status again from the database, and
     * the warnings about the database configuration.
     */
    public void refreshRows() {
        List<DerivationFormRow> newRows = new ArrayList<>();
        List<DerivationJob> jobs = getDerivationService().getJobs();
        for (int i = 0; i < jobs.size(); i++) {
            if (!(jobs.get(i) instanceof DerivationEngineJob job)) {
                continue;
            }
            DerivationEngine<?> engine = job.getDerivationEngine();
            DerivationCounts counts = null;
            LazyDerivationProblemModel problems = null;
            try {
                counts = engine.countAll();
                if (counts.problems() > 0) {
                    problems = new LazyDerivationProblemModel(engine.getName(), counts.problems(),
                            getPreviousProblems(i));
                }
            } catch (DAOException | RuntimeException e) {
                logger.error("Cannot count the rows of {}", job.getName(), e);
                counts = null;
            }
            newRows.add(new DerivationFormRow(i, Helper.getTranslation("derivation.type." + engine.getName()),
                    counts, problems));
        }
        jobTableRows = newRows;
        bufferPoolWarning = formBufferPoolWarning();
        stopwordWarning = formStopwordWarning();
        minTokenSizeWarning = formMinTokenSizeWarning();
        lastRefreshNanos = System.nanoTime();
    }

    /**
     * Returns the model of the problems shown so far for a job, so that the
     * paginated list keeps its page when the model is replaced.
     */
    private LazyDerivationProblemModel getPreviousProblems(int jobIndex) {
        if (Objects.isNull(jobTableRows)) {
            return null;
        }
        return jobTableRows.stream().filter(row -> row.getJobIndex() == jobIndex).findFirst()
                .map(DerivationFormRow::getProblems).orElse(null);
    }

    /**
     * Returns a warning if the buffer pool of the database is too small for fast
     * searches, with the recommended size. It is read together with the counts.
     *
     * @return translated warning, or an empty string
     */
    public String getBufferPoolWarning() {
        getRows();
        return bufferPoolWarning;
    }

    /**
     * Returns a warning if the database leaves out common words from the fulltext
     * index, so that searches for them find nothing. It is read together with the
     * counts.
     *
     * @return translated warning, or an empty string
     */
    public String getStopwordWarning() {
        getRows();
        return stopwordWarning;
    }

    private static String formStopwordWarning() {
        try {
            return getDerivationService().checkStopwords().orElse(false)
                    ? Helper.getTranslation("derivation.stopwordsEnabled")
                    : "";
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot read the stopword setting of the database: {}", e.getMessage());
            return "";
        }
    }

    /**
     * Returns a warning if the database indexes words of another minimum length
     * than Kitodo is configured for, so that searches for short words may find
     * nothing. It is read together with the counts.
     *
     * @return translated warning, or an empty string
     */
    public String getMinTokenSizeWarning() {
        getRows();
        return minTokenSizeWarning;
    }

    private static String formMinTokenSizeWarning() {
        try {
            OptionalLong databaseMinTokenSize = getDerivationService().checkMinTokenSize();
            return databaseMinTokenSize.isPresent()
                    ? Helper.getTranslation("derivation.minTokenSizeMismatch",
                        String.valueOf(databaseMinTokenSize.getAsLong()),
                        String.valueOf(ProcessTokens.getMinWordLength()))
                    : "";
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot read the minimum token size of the database: {}", e.getMessage());
            return "";
        }
    }

    private static String formBufferPoolWarning() {
        try {
            Optional<BufferPoolCheck> check = getDerivationService().checkBufferPool();
            if (check.isEmpty() || !check.get().isTooSmall()) {
                return "";
            }
            Locale locale = LocaleHelper.getCurrentLocale();
            return Helper.getTranslation("derivation.bufferPoolTooSmall",
                BufferPoolCheck.formatSize(check.get().bufferPoolSize(), locale),
                BufferPoolCheck.formatSize(check.get().derivationDataSize(), locale),
                BufferPoolCheck.formatSize(check.get().getRecommendedSize(), locale));
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot compare the buffer pool of the database with the size of the search data: {}",
                e.getMessage());
            return "";
        }
    }

    /**
     * Returns the heading of the list of rows with problems (errors or
     * warnings), for example "Problems (25)".
     *
     * @param row
     *            row of the derivation data table
     * @return the heading
     */
    public String getProblemsHeading(DerivationFormRow row) {
        return Helper.getTranslation("derivation.problems", formatCount(row.getCounts().problems()));
    }

    /**
     * Returns whether the derivation data of a row belongs to processes, so that
     * the problems can be linked to their processes.
     *
     * @param row
     *            row of the derivation data table
     * @return whether the source rows are processes
     */
    public boolean isProcessTable(DerivationFormRow row) {
        DerivationEngineJob job = getJobOfRow(row);
        return Objects.nonNull(job)
                && job.getDerivationEngine().getDerivation().getSourceClass().equals(Process.class);
    }

    /**
     * Returns the translated status of a row with problems.
     *
     * @param problem
     *            the row
     * @return "failed", "incomplete" or "warning", translated
     */
    public String getProblemStatus(DerivationFormProblem problem) {
        return Helper.getTranslation(switch (problem.getStatus()) {
            case FAILED -> "derivation.status.failed";
            case DEGRADED -> "derivation.status.degraded";
            case OK -> "derivation.status.warning";
        });
    }

    /**
     * Called every few seconds by the poll component of the derivation data tab.
     * While a job runs, and once after it has ended, the counts of derived rows
     * are read again, at most every {@value #COUNT_INTERVAL_SECONDS} seconds.
     */
    public void pollJobStatus() {
        boolean busy = false;
        for (DerivationFormRow row : getRows()) {
            busy |= isJobBusy(row);
        }
        boolean due = System.nanoTime() - lastRefreshNanos > TimeUnit.SECONDS.toNanos(COUNT_INTERVAL_SECONDS);
        if ((busy && due) || (wasBusy && !busy)) {
            refreshRows();
        }
        wasBusy = busy;
    }

    /**
     * Returns the share of source rows whose derived row is up to date.
     *
     * @param row
     *            row of the derivation data table
     * @return percent, from 0 to 100
     */
    public int getProgress(DerivationFormRow row) {
        if (row.isCountFailed()) {
            return 0;
        }
        long total = getTotalCount(row.getCounts());
        return total == 0 ? 100 : (int) (100 * getUpToDateCount(row.getCounts()) / total);
    }

    /**
     * Returns the number of up-to-date rows and of all rows, for example "1,234 /
     * 5,000".
     *
     * @param row
     *            row of the derivation data table
     * @return the counts, or an empty string if they could not be read
     */
    public String getCountText(DerivationFormRow row) {
        if (row.isCountFailed()) {
            return "";
        }
        return formatCount(getUpToDateCount(row.getCounts())) + " / " + formatCount(getTotalCount(row.getCounts()));
    }

    /**
     * Returns the counts of the rows that are not fine, for example "3 failed, 20
     * missing".
     *
     * @param row
     *            row of the derivation data table
     * @return the translated counts that are not zero
     */
    public String getCountDetails(DerivationFormRow row) {
        if (row.isCountFailed()) {
            return Helper.getTranslation("derivation.countFailed");
        }
        DerivationCounts counts = row.getCounts();
        List<String> details = new ArrayList<>();
        addCountDetail(details, "derivation.count.degraded", counts.degraded());
        addCountDetail(details, "derivation.count.failed", counts.failed());
        addCountDetail(details, "derivation.count.warning", counts.warned());
        addCountDetail(details, "derivation.count.missing", counts.missing());
        addCountDetail(details, "derivation.count.outdated", counts.outdated());
        addCountDetail(details, "derivation.count.stale", counts.stale());
        return String.join(", ", details);
    }

    private static void addCountDetail(List<String> details, String key, long count) {
        if (count > 0) {
            details.add(Helper.getTranslation(key, formatCount(count)));
        }
    }

    private static String formatCount(long count) {
        return NumberFormat.getIntegerInstance(LocaleHelper.getCurrentLocale()).format(count);
    }

    private static long getTotalCount(DerivationCounts counts) {
        return counts.ok() + counts.degraded() + counts.failed() + counts.missing();
    }

    private static long getUpToDateCount(DerivationCounts counts) {
        return Math.max(0, counts.ok() + counts.degraded() + counts.failed() - counts.outdatedOrStale());
    }

    /**
     * Returns whether the job of a row is running, waiting to run, or has a
     * rebuild or optimization requested.
     *
     * @param row
     *            row of the derivation data table
     * @return whether the job is busy
     */
    public boolean isJobBusy(DerivationFormRow row) {
        DerivationEngineJob job = getJobOfRow(row);
        if (Objects.isNull(job)) {
            return false;
        }
        DerivationService service = getDerivationService();
        return service.isRunning(job) || service.isQueued(job) || job.isFullRebuildRequested()
                || job.isOutputOptimizationRequested();
    }

    /**
     * Returns whether a row needs the attention of an administrator: its counts
     * could not be read, rows failed, or the last run of its job failed.
     *
     * @param row
     *            row of the derivation data table
     * @return whether there are problems
     */
    public boolean hasProblems(DerivationFormRow row) {
        if (row.isCountFailed() || row.getCounts().failed() > 0) {
            return true;
        }
        DerivationJobStatus status = getJobStatus(row);
        return Objects.nonNull(status) && Objects.nonNull(status.lastFailure())
                && (Objects.isNull(status.lastSuccess()) || status.lastFailure().isAfter(status.lastSuccess()));
    }

    /**
     * Returns whether all rows are up to date and nothing is going on.
     *
     * @param row
     *            row of the derivation data table
     * @return whether the row is fine
     */
    public boolean isUpToDateAndIdle(DerivationFormRow row) {
        return !isJobBusy(row) && !hasProblems(row) && row.getCounts().missing() == 0
                && row.getCounts().outdatedOrStale() == 0;
    }

    /**
     * Returns when the job of a row last succeeded and last failed, with the
     * error, as tooltip.
     *
     * @param row
     *            row of the derivation data table
     * @return one line per outcome that occurred
     */
    public String getRunHistory(DerivationFormRow row) {
        DerivationJobStatus status = getJobStatus(row);
        List<String> lines = new ArrayList<>();
        if (Objects.nonNull(status) && Objects.nonNull(status.lastSuccess())) {
            lines.add(Helper.getTranslation("derivation.lastSuccess") + ": "
                    + TIME_FORMAT.format(status.lastSuccess()));
        }
        if (Objects.nonNull(status) && Objects.nonNull(status.lastFailure())) {
            lines.add(Helper.getTranslation("derivation.lastFailure") + ": "
                    + TIME_FORMAT.format(status.lastFailure()) + " (" + Objects.toString(status.lastError(), "")
                    + ")");
        }
        return String.join("\n", lines);
    }

    /**
     * Returns whether the user may start, cancel and speed up jobs.
     *
     * @return whether the user may edit the index
     */
    public boolean isJobControlAllowed() {
        return ServiceManager.getSecurityAccessService().hasAuthorityToEditIndex();
    }

    /**
     * Starts a full check of the derivation data of a row.
     *
     * @param row
     *            row of the derivation data table
     * @param speed
     *            whether the job pauses after each step
     */
    public void checkNow(DerivationFormRow row, DerivationSpeed speed) {
        DerivationEngineJob job = getJobOfRow(row);
        if (!isJobControlAllowed() || Objects.isNull(job)) {
            return;
        }
        if (getDerivationService().runNow(job, new DerivationRunRequest(speed, DerivationScope.FULL_CHECK))) {
            Helper.setMessage("derivation.checkQueued");
        } else {
            Helper.setMessage("derivation.alreadyQueued");
        }
    }

    /**
     * Derives all derivation data of a row again.
     *
     * @param row
     *            row of the derivation data table
     * @param speed
     *            whether the job pauses after each step
     */
    public void rebuildAll(DerivationFormRow row, DerivationSpeed speed) {
        DerivationEngineJob job = getJobOfRow(row);
        if (!isJobControlAllowed() || Objects.isNull(job)) {
            return;
        }
        logger.info("Full rebuild of {} ({}) requested by {}", job.getName(), speed, getCurrentUserName());
        job.requestFullRebuild();
        getDerivationService().runNow(job, new DerivationRunRequest(speed, DerivationScope.FULL_CHECK));
        Helper.setMessage("derivation.rebuildQueued");
    }

    /**
     * Cleans up the storage of the derivation data of a row, see
     * {@link DerivationEngine#optimizeOutputs()}.
     *
     * @param row
     *            row of the derivation data table
     */
    public void optimizeStoredData(DerivationFormRow row) {
        DerivationEngineJob job = getJobOfRow(row);
        if (!isJobControlAllowed() || Objects.isNull(job)) {
            return;
        }
        logger.info("Optimization of {} requested by {}", job.getName(), getCurrentUserName());
        job.requestOutputOptimization();
        getDerivationService().runNow(job, new DerivationRunRequest(DerivationSpeed.FAST, DerivationScope.PENDING));
        Helper.setMessage("derivation.optimizeQueued");
    }

    /**
     * Cancels the job of a row: its run in progress, its waiting run, and a
     * requested rebuild or optimization.
     *
     * @param row
     *            row of the derivation data table
     */
    public void cancelJob(DerivationFormRow row) {
        DerivationEngineJob job = getJobOfRow(row);
        if (!isJobControlAllowed() || Objects.isNull(job)) {
            return;
        }
        boolean requested = job.isFullRebuildRequested() || job.isOutputOptimizationRequested();
        boolean cancelled = getDerivationService().cancelJob(job) || requested;
        job.cancelFullRebuildRequest();
        job.cancelOutputOptimizationRequest();
        if (cancelled) {
            logger.info("{} cancelled by {}", job.getName(), getCurrentUserName());
            Helper.setMessage("derivation.cancelled");
        }
    }

    /**
     * Switches the running job of a row between fast and slow.
     *
     * @param row
     *            row of the derivation data table
     */
    public void toggleSpeed(DerivationFormRow row) {
        DerivationEngineJob job = getJobOfRow(row);
        if (!isJobControlAllowed() || Objects.isNull(job) || !isSpeedSwitchable(row)) {
            return;
        }
        DerivationSpeed newSpeed = isCurrentRunFast() ? DerivationSpeed.SLOW : DerivationSpeed.FAST;
        if (getDerivationService().setJobSpeed(job, newSpeed)) {
            logger.info("{} switched to {} by {}", job.getName(), newSpeed, getCurrentUserName());
        }
    }

    /**
     * Returns whether the job of a row is running now.
     *
     * @param row
     *            row of the derivation data table
     * @return whether it is running
     */
    private boolean isJobRunning(DerivationFormRow row) {
        DerivationEngineJob job = getJobOfRow(row);
        return Objects.nonNull(job) && getDerivationService().isRunning(job);
    }

    /**
     * Returns whether the speed of the job of a row can be switched: while it
     * is running, except during the optimization, which has no pauses.
     *
     * @param row
     *            row of the derivation data table
     * @return whether the button that switches the speed is shown
     */
    public boolean isSpeedSwitchable(DerivationFormRow row) {
        DerivationJobContext context = getDerivationService().getCurrentJobContext();
        return isJobRunning(row) && Objects.nonNull(context) && !OPTIMIZE_STEP.equals(context.getCurrentStep());
    }

    /**
     * Returns the label of the button that switches the speed of the running
     * job.
     *
     * @return "Switch to slow" or "Switch to fast", translated
     */
    public String getToggleSpeedLabel() {
        return Helper.getTranslation(isCurrentRunFast() ? "derivation.switchToSlow" : "derivation.switchToFast");
    }

    /**
     * Returns what the job of a row is doing: its step and speed if it is
     * running, or what it is waiting for.
     *
     * @param row
     *            row of the derivation data table
     * @return translated state, or an empty string if the job is idle
     */
    public String getJobState(DerivationFormRow row) {
        DerivationEngineJob job = getJobOfRow(row);
        if (Objects.isNull(job)) {
            return "";
        }
        DerivationService service = getDerivationService();
        DerivationJobContext context = service.getCurrentJobContext();
        if (service.isRunning(job) && Objects.nonNull(context)) {
            String step = getStepText(context.getCurrentStep());
            if (OPTIMIZE_STEP.equals(context.getCurrentStep())) {
                // the optimization has no pauses, so there is no speed to show
                return step;
            }
            String speedText = Helper.getTranslation(isCurrentRunFast() ? "derivation.state.fast"
                    : "derivation.state.slow");
            /* the counts of the table show how far the other steps are; only the check for changed external
               data has no count of its own, so its progress is shown here */
            if (CHANGED_EXTERNAL_STEP.equals(context.getCurrentStep())) {
                return Helper.getTranslation("derivation.state.runningChecked", step,
                    formatCount(context.getCheckedCount()), formatCount(context.getStepProcessedCount()), speedText);
            }
            return Helper.getTranslation("derivation.state.running", step, speedText);
        }
        if (service.isQueued(job)) {
            return Helper.getTranslation("derivation.state.queued");
        }
        if (job.isFullRebuildRequested()) {
            return Helper.getTranslation("derivation.state.rebuildRequested");
        }
        if (job.isOutputOptimizationRequested()) {
            return Helper.getTranslation("derivation.state.optimizeRequested");
        }
        return "";
    }

    /**
     * Returns the state of the background service, with the time of the next
     * scheduled check if it is waiting for one.
     *
     * @return translated state
     */
    public String getServiceState() {
        DerivationService service = getDerivationService();
        if (service.getPhase() == DerivationServicePhase.RUNNING) {
            return Helper.getTranslation("derivation.service.running");
        }
        Instant nextRun = service.getNextScheduledRun();
        if (service.getPhase() == DerivationServicePhase.IDLE && Objects.nonNull(nextRun)) {
            return Helper.getTranslation("derivation.service.idleUntil", TIME_FORMAT.format(nextRun));
        }
        return Helper.getTranslation("derivation.service." + service.getPhase().name().toLowerCase());
    }

    /**
     * Returns the translation of a step of a job, or the step itself if it has
     * no message key.
     */
    private static String getStepText(String step) {
        String key = "derivation.step." + step;
        String text = Helper.getTranslation(key);
        return key.equals(text) ? step : text;
    }

    private static boolean isCurrentRunFast() {
        DerivationJobContext context = getDerivationService().getCurrentJobContext();
        return Objects.nonNull(context) && context.getSpeed() == DerivationSpeed.FAST;
    }

    private static String getCurrentUserName() {
        return ServiceManager.getUserService().getCurrentUser().getFullName();
    }

    private static DerivationEngineJob getJobOfRow(DerivationFormRow row) {
        List<DerivationJob> jobs = getDerivationService().getJobs();
        return row.getJobIndex() < jobs.size() && jobs.get(row.getJobIndex()) instanceof DerivationEngineJob job ? job
                : null;
    }

    private static DerivationJobStatus getJobStatus(DerivationFormRow row) {
        List<DerivationJobStatus> statuses = getDerivationService().getJobStatuses();
        return row.getJobIndex() < statuses.size() ? statuses.get(row.getJobIndex()) : null;
    }

    private static DerivationService getDerivationService() {
        return DerivationService.getInstance();
    }
}
