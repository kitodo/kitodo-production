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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import jakarta.faces.view.ViewScoped;
import jakarta.inject.Named;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.production.helper.Helper;
import org.kitodo.production.helper.LocaleHelper;
import org.kitodo.production.model.LazyDerivationProblemModel;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.production.services.derivation.BufferPoolCheck;
import org.kitodo.production.services.derivation.DerivationJob;
import org.kitodo.production.services.derivation.DerivationJobStatus;
import org.kitodo.production.services.derivation.DerivationRunRequest;
import org.kitodo.production.services.derivation.DerivationScope;
import org.kitodo.production.services.derivation.DerivationService;
import org.kitodo.production.services.derivation.DerivationServicePhase;
import org.kitodo.production.services.derivation.DerivationSpeed;
import org.kitodo.production.services.derivation.EngineDerivationJob;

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

    private List<DerivationFormRow> jobTableRows;
    private String bufferPoolWarning = "";
    private String stopwordWarning = "";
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
            DerivationJob job = jobs.get(i);
            if (job instanceof EngineDerivationJob derivationJob) {
                DerivationEngine<?> engine = derivationJob.getDerivationEngine();
                DerivationFormRow row = new DerivationFormRow(i,
                        Helper.getTranslation("derivation.derivation." + engine.getName()), true);
                try {
                    Map<DerivationStatus, Long> counts = engine.countByStatus();
                    row.setCounts(counts.getOrDefault(DerivationStatus.OK, 0L),
                        counts.getOrDefault(DerivationStatus.DEGRADED, 0L),
                        counts.getOrDefault(DerivationStatus.FAILED, 0L), engine.countCompleteWithWarnings(),
                        engine.countMissing(), engine.countOutdated(), engine.countStale(),
                        engine.countOutdatedOrStale());
                    if (row.getProblemCount() > 0) {
                        row.setProblems(new LazyDerivationProblemModel(engine.getName(), row.getProblemCount(),
                                getPreviousProblems(i)));
                    }
                } catch (DAOException | RuntimeException e) {
                    logger.error("Cannot count the rows of {}", job.getName(), e);
                    row.setCountFailed();
                }
                newRows.add(row);
            } else {
                newRows.add(new DerivationFormRow(i, job.getName(), false));
            }
        }
        jobTableRows = newRows;
        bufferPoolWarning = formBufferPoolWarning();
        stopwordWarning = formStopwordWarning();
        lastRefreshNanos = System.nanoTime();
    }

    /**
     * Returns the model of the incomplete rows shown so far for a job, so that
     * the paginated list of incomplete rows keeps its page when the model is
     * replaced.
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
     * @return translated warning, or an empty string if there is nothing to warn
     *         about
     */
    public String getBufferPoolWarning() {
        if (Objects.isNull(jobTableRows)) {
            refreshRows();
        }
        return bufferPoolWarning;
    }

    /**
     * Returns a warning if the database leaves out common words from the fulltext
     * index, so that searches for them find nothing, with instructions how to fix
     * it. It is read together with the counts.
     *
     * @return translated warning, or an empty string if there is nothing to warn
     *         about
     */
    public String getStopwordWarning() {
        if (Objects.isNull(jobTableRows)) {
            refreshRows();
        }
        return stopwordWarning;
    }

    /**
     * Returns the warning that the database leaves out stopwords, or an empty
     * string.
     */
    private static String formStopwordWarning() {
        try {
            if (!getDerivationService().checkStopwords().orElse(false)) {
                return "";
            }
            return Helper.getTranslation("derivation.stopwordsEnabled");
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot read the stopword setting of the database: {}", e.getMessage());
            return "";
        }
    }

    /**
     * Returns the warning that the buffer pool of the database is too small for
     * the search data, or an empty string.
     */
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
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return the heading
     */
    public String getProblemsHeading(DerivationFormRow row) {
        return Helper.getTranslation("derivation.problems", formatCount(row.getProblemCount()));
    }

    /**
     * Returns whether the derivation data of a row belongs to processes, so that the
     * incomplete rows can be linked to their processes.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return whether the source rows are processes
     */
    public boolean isProcessTable(DerivationFormRow row) {
        return getJobOfRow(row) instanceof EngineDerivationJob derivationJob
                && derivationJob.getDerivationEngine().getDerivation().getSourceClass().equals(Process.class);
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
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return percent, from 0 to 100
     */
    public int getProgress(DerivationFormRow row) {
        long total = getTotalCount(row);
        if (!row.isTable() || row.isCountFailed() || total == 0) {
            return row.isTable() && !row.isCountFailed() ? 100 : 0;
        }
        return (int) (100 * getUpToDateCount(row) / total);
    }

    /**
     * Returns the number of up-to-date rows and the number of source rows in the
     * locale of the user, for example "1,200 / 1,250".
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return the numbers, or an empty string if they are not known
     */
    public String getCountText(DerivationFormRow row) {
        if (!row.isTable() || row.isCountFailed()) {
            return "";
        }
        return formatCount(getUpToDateCount(row)) + " / " + formatCount(getTotalCount(row));
    }

    /**
     * Returns the counts of derived rows that need attention, shown in the
     * column next to the progress of a job, leaving out those that are zero,
     * for example "3 incomplete, 5 missing".
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return translated counts, or an empty string if there are none
     */
    public String getCountDetails(DerivationFormRow row) {
        if (row.isCountFailed()) {
            return Helper.getTranslation("derivation.countFailed");
        }
        List<String> details = new ArrayList<>();
        addCountDetail(details, "derivation.count.degraded", row.getDegraded());
        addCountDetail(details, "derivation.count.failed", row.getFailed());
        addCountDetail(details, "derivation.count.warning", row.getWarned());
        addCountDetail(details, "derivation.count.missing", row.getMissing());
        addCountDetail(details, "derivation.count.outdated", row.getOutdated());
        addCountDetail(details, "derivation.count.stale", row.getStale());
        return String.join(", ", details);
    }

    /**
     * Adds a translated count, such as "5 missing", to the list of counts that
     * need attention (see {@link #getCountDetails(DerivationFormRow)}), if it
     * is greater than zero.
     */
    private static void addCountDetail(List<String> details, String key, long count) {
        if (count > 0) {
            details.add(Helper.getTranslation(key, formatCount(count)));
        }
    }

    /**
     * Formats a count of rows with the grouping separators of the locale of the
     * user.
     */
    private static String formatCount(long count) {
        return NumberFormat.getIntegerInstance(LocaleHelper.getCurrentLocale()).format(count);
    }

    /**
     * Returns the number of source rows of the derived table shown in a row:
     * all derived rows plus the missing ones.
     */
    private static long getTotalCount(DerivationFormRow row) {
        return row.getOk() + row.getDegraded() + row.getFailed() + row.getMissing();
    }

    /**
     * Returns the number of derived rows that are neither outdated nor stale.
     */
    private static long getUpToDateCount(DerivationFormRow row) {
        return Math.max(0, row.getOk() + row.getDegraded() + row.getFailed() - row.getOutdatedOrStale());
    }

    /**
     * Returns whether the job of a row is running or waiting to run.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return whether the job is busy
     */
    public boolean isJobBusy(DerivationFormRow row) {
        DerivationJob job = getJobOfRow(row);
        if (Objects.isNull(job)) {
            return false;
        }
        DerivationService service = getDerivationService();
        return service.isRunning(job) || service.isQueued(job)
                || (job instanceof EngineDerivationJob derivationJob && (derivationJob.isFullRebuildRequested()
                        || derivationJob.isOutputOptimizationRequested()));
    }

    /**
     * Returns whether something needs attention: rows failed, the counts could
     * not be read, or the last run of the job failed.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return whether there is a problem
     */
    public boolean hasProblems(DerivationFormRow row) {
        if (row.isCountFailed() || row.getFailed() > 0) {
            return true;
        }
        DerivationJobStatus status = getJobStatus(row);
        return Objects.nonNull(status) && Objects.nonNull(status.lastFailure())
                && (Objects.isNull(status.lastSuccess()) || status.lastFailure().isAfter(status.lastSuccess()));
    }

    /**
     * Returns whether the data of a row is complete and up to date, and its job is
     * idle.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return whether everything is fine
     */
    public boolean isUpToDateAndIdle(DerivationFormRow row) {
        return !isJobBusy(row) && !hasProblems(row) && row.getMissing() == 0 && row.getOutdatedOrStale() == 0;
    }

    /**
     * Returns when the job of a row last succeeded and failed, with the error,
     * for the tooltip of the job state.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return translated text
     */
    public String getRunHistory(DerivationFormRow row) {
        List<String> lines = new ArrayList<>();
        String lastSuccess = getLastSuccess(row);
        if (!lastSuccess.isEmpty()) {
            lines.add(Helper.getTranslation("derivation.lastSuccess") + ": " + lastSuccess);
        }
        String lastFailure = getLastFailure(row);
        if (!lastFailure.isEmpty()) {
            lines.add(Helper.getTranslation("derivation.lastFailure") + ": " + lastFailure + " ("
                    + getLastError(row) + ")");
        }
        return String.join("\n", lines);
    }

    /**
     * Returns whether the current user may start checks and rebuilds.
     *
     * @return whether the user may change the derivation data
     */
    public boolean isJobControlAllowed() {
        return ServiceManager.getSecurityAccessService().hasAuthorityToEditIndex();
    }

    /**
     * Runs a full check of the job of a row as soon as the background thread is
     * free.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @param speed
     *            fast, or slow for live systems
     */
    public void checkNow(DerivationFormRow row, DerivationSpeed speed) {
        if (!isJobControlAllowed()) {
            return;
        }
        DerivationJob job = getJobOfRow(row);
        if (Objects.nonNull(job)) {
            if (getDerivationService().runNow(job, new DerivationRunRequest(speed, DerivationScope.FULL_CHECK))) {
                Helper.setMessage("derivation.checkQueued");
            } else {
                Helper.setMessage("derivation.alreadyQueued");
            }
        }
    }

    /**
     * Derives all rows of a table again, in the background. The rows keep their
     * data until they are derived again, so searches keep working meanwhile.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @param speed
     *            fast, or slow for live systems
     */
    public void rebuildAll(DerivationFormRow row, DerivationSpeed speed) {
        if (!isJobControlAllowed()) {
            return;
        }
        if (getJobOfRow(row) instanceof EngineDerivationJob derivationJob) {
            logger.info("Full rebuild of {} ({}) requested by {}", derivationJob.getName(), speed,
                ServiceManager.getUserService().getCurrentUser().getFullName());
            derivationJob.requestFullRebuild();
            getDerivationService().runNow(derivationJob,
                new DerivationRunRequest(speed, DerivationScope.FULL_CHECK));
            Helper.setMessage("derivation.rebuildQueued");
        }
    }

    /**
     * Cleans up the stored data of a table in the background, which makes
     * searching and saving faster after many changes. Searches keep working
     * meanwhile, but the database does not write to the table until the end,
     * so saves wait. That is why this is only done on request.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     */
    public void optimizeStoredData(DerivationFormRow row) {
        if (!isJobControlAllowed()) {
            return;
        }
        if (getJobOfRow(row) instanceof EngineDerivationJob derivationJob) {
            logger.info("Optimization of {} requested by {}", derivationJob.getName(),
                ServiceManager.getUserService().getCurrentUser().getFullName());
            derivationJob.requestOutputOptimization();
            getDerivationService().runNow(derivationJob,
                new DerivationRunRequest(DerivationSpeed.FAST, DerivationScope.PENDING));
            Helper.setMessage("derivation.optimizeQueued");
        }
    }

    /**
     * Cancels the running or waiting run of the job of a row. What it has derived
     * so far is kept; the rest is derived in its next scheduled run. A requested
     * full rebuild or optimization that has not started yet is withdrawn.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     */
    public void cancelJob(DerivationFormRow row) {
        if (!isJobControlAllowed()) {
            return;
        }
        DerivationJob job = getJobOfRow(row);
        if (Objects.isNull(job)) {
            return;
        }
        boolean cancelled = getDerivationService().cancelJob(job);
        if (job instanceof EngineDerivationJob derivationJob && derivationJob.isFullRebuildRequested()) {
            derivationJob.cancelFullRebuildRequest();
            cancelled = true;
        }
        if (job instanceof EngineDerivationJob derivationJob && derivationJob.isOutputOptimizationRequested()) {
            derivationJob.cancelOutputOptimizationRequest();
            cancelled = true;
        }
        if (cancelled) {
            logger.info("{} cancelled by {}", job.getName(),
                ServiceManager.getUserService().getCurrentUser().getFullName());
            Helper.setMessage("derivation.cancelled");
        }
    }

    /**
     * Switches the running job of a row between fast and slow.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     */
    public void toggleSpeed(DerivationFormRow row) {
        if (!isJobControlAllowed()) {
            return;
        }
        DerivationJob job = getJobOfRow(row);
        if (Objects.nonNull(job) && getDerivationService().isRunning(job)) {
            DerivationSpeed newSpeed = getDerivationService().getCurrentRunSpeed() == DerivationSpeed.FAST
                    ? DerivationSpeed.SLOW
                    : DerivationSpeed.FAST;
            if (getDerivationService().setJobSpeed(job, newSpeed)) {
                logger.info("{} switched to {} by {}", job.getName(), newSpeed,
                    ServiceManager.getUserService().getCurrentUser().getFullName());
            }
        }
    }

    /**
     * Returns whether the job of a row is running now.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return whether it is running
     */
    public boolean isJobRunning(DerivationFormRow row) {
        DerivationJob job = getJobOfRow(row);
        return Objects.nonNull(job) && getDerivationService().isRunning(job);
    }

    /**
     * Returns the label of the button that switches the running job between fast
     * and slow.
     *
     * @return translated label
     */
    public String getToggleSpeedLabel() {
        return Helper.getTranslation(getDerivationService().getCurrentRunSpeed() == DerivationSpeed.FAST
                ? "derivation.switchToSlow"
                : "derivation.switchToFast");
    }

    /**
     * Returns what the job of a row is doing.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return translated state, or an empty string if it is waiting for its
     *         schedule
     */
    public String getJobState(DerivationFormRow row) {
        DerivationJob job = getJobOfRow(row);
        if (Objects.isNull(job)) {
            return "";
        }
        DerivationService service = getDerivationService();
        if (service.isRunning(job)) {
            String step = getStepText(service.getCurrentStep());
            String speedText = Helper.getTranslation(service.getCurrentRunSpeed() == DerivationSpeed.FAST
                    ? "derivation.state.fast"
                    : "derivation.state.slow");
            /* the counts of the table show how far the other steps are; only the check for changed external
               data has no count of its own, so its progress is shown here */
            if (CHANGED_EXTERNAL_STEP.equals(service.getCurrentStep())) {
                return Helper.getTranslation("derivation.state.runningChecked", step,
                    formatCount(service.getCheckedCount()), formatCount(service.getStepProcessedCount()), speedText);
            }
            return Helper.getTranslation("derivation.state.running", step, speedText);
        }
        if (service.isQueued(job)) {
            return Helper.getTranslation("derivation.state.queued");
        }
        if (job instanceof EngineDerivationJob derivationJob && derivationJob.isFullRebuildRequested()) {
            return Helper.getTranslation("derivation.state.rebuildRequested");
        }
        if (job instanceof EngineDerivationJob derivationJob && derivationJob.isOutputOptimizationRequested()) {
            return Helper.getTranslation("derivation.state.optimizeRequested");
        }
        return "";
    }

    /**
     * Returns when the last run of the job of a row succeeded.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return formatted time, or an empty string
     */
    public String getLastSuccess(DerivationFormRow row) {
        DerivationJobStatus status = getJobStatus(row);
        return Objects.nonNull(status) ? formatTime(status.lastSuccess()) : "";
    }

    /**
     * Returns when the last run of the job of a row failed.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return formatted time, or an empty string
     */
    public String getLastFailure(DerivationFormRow row) {
        DerivationJobStatus status = getJobStatus(row);
        return Objects.nonNull(status) ? formatTime(status.lastFailure()) : "";
    }

    /**
     * Returns the error of the last failed run of the job of a row.
     *
     * @param row
     *            row of the derivation data table on the system page, showing one
     *            background job
     * @return the error, or an empty string
     */
    public String getLastError(DerivationFormRow row) {
        DerivationJobStatus status = getJobStatus(row);
        return Objects.nonNull(status) ? Objects.toString(status.lastError(), "") : "";
    }

    /**
     * Returns the state of the background service. While it waits, the time of the
     * next scheduled check is shown, if there is one.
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
            return Helper.getTranslation("derivation.service.idleUntil", formatTime(nextRun));
        }
        return Helper.getTranslation("derivation.service." + service.getPhase().name().toLowerCase());
    }

    /**
     * Returns the translated name of a job step, such as "outdated", or the
     * step itself if there is no translation.
     */
    private static String getStepText(String step) {
        String key = "derivation.step." + step;
        String text = Helper.getTranslation(key);
        return key.equals(text) ? step : text;
    }

    /**
     * Returns the job shown in a row, or {@code null} if there is none.
     */
    private DerivationJob getJobOfRow(DerivationFormRow row) {
        List<DerivationJob> jobs = getDerivationService().getJobs();
        return row.getJobIndex() < jobs.size() ? jobs.get(row.getJobIndex()) : null;
    }

    /**
     * Returns the outcome of the last runs of the job shown in a row, with
     * times of the last success and failure, or {@code null}.
     */
    private DerivationJobStatus getJobStatus(DerivationFormRow row) {
        List<DerivationJobStatus> statuses = getDerivationService().getJobStatuses();
        return row.getJobIndex() < statuses.size() ? statuses.get(row.getJobIndex()) : null;
    }

    /**
     * Formats a time for the derivation data tab, or returns an empty string for
     * {@code null}.
     */
    private static String formatTime(Instant instant) {
        return Objects.nonNull(instant) ? TIME_FORMAT.format(instant) : "";
    }

    /**
     * Returns the background service that keeps the derivation data up to date.
     */
    private static DerivationService getDerivationService() {
        return DerivationService.getInstance();
    }
}
