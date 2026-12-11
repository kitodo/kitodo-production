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
import org.kitodo.data.database.beans.DerivedBean;
import org.kitodo.data.database.beans.Process;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.kitodo.production.helper.Helper;
import org.kitodo.production.helper.LocaleHelper;
import org.kitodo.production.services.ServiceManager;
import org.kitodo.production.services.derived.BufferPoolCheck;
import org.kitodo.production.services.derived.DerivedDataJob;
import org.kitodo.production.services.derived.DerivedDataService;
import org.kitodo.production.services.derived.DerivedDataService.JobStatus;
import org.kitodo.production.services.derived.DerivedTableJob;

/**
 * Backing bean of the tab that shows the state of the derived data, such as the
 * search data of the processes, and lets administrators check or rebuild it.
 *
 * <p>
 * The row counts are read from the database when the tab is opened and when the
 * user refreshes them, as counting can take a moment on large tables. The state
 * of the background service is cheap to read and is polled.
 */
@Named("DerivedDataForm")
@ViewScoped
public class DerivedDataForm implements Serializable {
    private static final Logger logger = LogManager.getLogger(DerivedDataForm.class);

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    /**
     * While a job runs, the counts are read again at most this often, so that the
     * progress bars move without loading the database too much.
     */
    private static final long COUNT_INTERVAL_SECONDS = 10;

    /**
     * How many incomplete rows are listed with their errors.
     */
    private static final int MAX_PROBLEMS = 10;

    private List<DerivedDataFormRow> rows;
    private String bufferPoolWarning = "";
    private String stopwordWarning = "";
    private long lastRefresh;
    private boolean wasBusy;

    /**
     * Returns the rows of the table, one per job. The counts are read on first
     * access.
     *
     * @return the rows
     */
    public List<DerivedDataFormRow> getRows() {
        if (Objects.isNull(rows)) {
            refresh();
        }
        return rows;
    }

    /**
     * Reads the row counts again.
     */
    public void refresh() {
        List<DerivedDataFormRow> newRows = new ArrayList<>();
        List<DerivedDataJob> jobs = getService().getJobs();
        for (int i = 0; i < jobs.size(); i++) {
            DerivedDataJob job = jobs.get(i);
            if (job instanceof DerivedTableJob tableJob) {
                DerivedDAO<?> dao = tableJob.getDao();
                DerivedDataFormRow row = new DerivedDataFormRow(i,
                        Helper.getTranslation("derivedData.table." + dao.getDerivation().getName()), true);
                try {
                    Map<DerivationStatus, Long> counts = dao.countByStatus();
                    row.setCounts(counts.getOrDefault(DerivationStatus.OK, 0L),
                        counts.getOrDefault(DerivationStatus.DEGRADED, 0L),
                        counts.getOrDefault(DerivationStatus.FAILED, 0L), dao.countWithoutRow(), dao.countOutdated());
                    if (row.getDegraded() + row.getFailed() > 0) {
                        row.setProblems(loadProblems(dao));
                    }
                } catch (DAOException | RuntimeException e) {
                    logger.error("Cannot count the rows of {}", job.getName(), e);
                    row.setCountFailed();
                }
                newRows.add(row);
            } else {
                newRows.add(new DerivedDataFormRow(i, job.getName(), false));
            }
        }
        rows = newRows;
        bufferPoolWarning = formBufferPoolWarning();
        stopwordWarning = formStopwordWarning();
        lastRefresh = System.nanoTime();
    }

    /**
     * Returns a warning if the buffer pool of the database is too small for fast
     * searches, with the recommended size. It is read together with the counts.
     *
     * @return translated warning, or an empty string if there is nothing to warn
     *         about
     */
    public String getBufferPoolWarning() {
        if (Objects.isNull(rows)) {
            refresh();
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
        if (Objects.isNull(rows)) {
            refresh();
        }
        return stopwordWarning;
    }

    private static String formStopwordWarning() {
        try {
            if (!getService().checkStopwords().orElse(false)) {
                return "";
            }
            return Helper.getTranslation("derivedData.stopwordsEnabled");
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot read the stopword setting of the database: {}", e.getMessage());
            return "";
        }
    }

    private static String formBufferPoolWarning() {
        try {
            Optional<BufferPoolCheck> check = getService().checkBufferPool();
            if (check.isEmpty() || !check.get().isTooSmall()) {
                return "";
            }
            Locale locale = LocaleHelper.getCurrentLocale();
            return Helper.getTranslation("derivedData.bufferPoolTooSmall",
                BufferPoolCheck.formatSize(check.get().bufferPoolSize(), locale),
                BufferPoolCheck.formatSize(check.get().derivedDataSize(), locale),
                BufferPoolCheck.formatSize(check.get().getRecommendedSize(), locale));
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot compare the buffer pool of the database with the size of the search data: {}",
                e.getMessage());
            return "";
        }
    }

    /**
     * Loads the first incomplete rows of a table, with the titles of their source
     * rows if these are processes.
     */
    private static List<DerivedDataFormProblem> loadProblems(DerivedDAO<?> dao) throws DAOException {
        List<? extends DerivedBean> incomplete = dao.getIncompleteRows(MAX_PROBLEMS);
        Map<Integer, String> titles = Map.of();
        if (dao.getDerivation().getSourceClass().equals(Process.class)) {
            titles = ServiceManager.getProcessService()
                    .getTitles(incomplete.stream().map(DerivedBean::getId).toList());
        }
        List<DerivedDataFormProblem> problems = new ArrayList<>(incomplete.size());
        for (DerivedBean bean : incomplete) {
            problems.add(new DerivedDataFormProblem(bean.getId(), titles.getOrDefault(bean.getId(), ""),
                    bean.getDerivedStatus() == DerivationStatus.FAILED, bean.getDerivedError()));
        }
        return problems;
    }

    /**
     * Returns the heading of the list of incomplete rows, for example "Problems
     * (10 of 25)".
     *
     * @param row
     *            the row
     * @return the heading
     */
    public String getProblemsHeading(DerivedDataFormRow row) {
        return Helper.getTranslation("derivedData.problems", formatCount(row.getProblems().size()),
            formatCount(row.getDegraded() + row.getFailed()));
    }

    /**
     * Returns whether the derived data of a row belongs to processes, so that the
     * incomplete rows can be linked to their processes.
     *
     * @param row
     *            the row
     * @return whether the source rows are processes
     */
    public boolean isProcessTable(DerivedDataFormRow row) {
        return getJob(row) instanceof DerivedTableJob tableJob
                && tableJob.getDao().getDerivation().getSourceClass().equals(Process.class);
    }

    /**
     * Returns the translated status of an incomplete row.
     *
     * @param problem
     *            the incomplete row
     * @return "failed" or "incomplete", translated
     */
    public String getProblemStatus(DerivedDataFormProblem problem) {
        return Helper.getTranslation(problem.isFailed() ? "derivedData.status.failed" : "derivedData.status.degraded");
    }

    /**
     * Called regularly by the page. While a job runs, and once after it has
     * ended, the counts are read again, at most every
     * {@value #COUNT_INTERVAL_SECONDS} seconds.
     */
    public void poll() {
        boolean busy = false;
        for (DerivedDataFormRow row : getRows()) {
            busy |= isBusy(row);
        }
        boolean due = System.nanoTime() - lastRefresh > TimeUnit.SECONDS.toNanos(COUNT_INTERVAL_SECONDS);
        if ((busy && due) || (wasBusy && !busy)) {
            refresh();
        }
        wasBusy = busy;
    }

    /**
     * Returns the share of source rows whose derived row is up to date.
     *
     * @param row
     *            the row
     * @return percent, from 0 to 100
     */
    public int getProgress(DerivedDataFormRow row) {
        long total = getTotal(row);
        if (!row.isTable() || row.isCountFailed() || total == 0) {
            return row.isTable() && !row.isCountFailed() ? 100 : 0;
        }
        return (int) (100 * getUpToDate(row) / total);
    }

    /**
     * Returns the number of up-to-date rows and the number of source rows in the
     * locale of the user, for example "1,200 / 1,250".
     *
     * @param row
     *            the row
     * @return the numbers, or an empty string if they are not known
     */
    public String getCountText(DerivedDataFormRow row) {
        if (!row.isTable() || row.isCountFailed()) {
            return "";
        }
        return formatCount(getUpToDate(row)) + " / " + formatCount(getTotal(row));
    }

    /**
     * Returns the counts that need attention, leaving out those that are zero,
     * for example "3 incomplete, 5 missing".
     *
     * @param row
     *            the row
     * @return translated counts, or an empty string if there are none
     */
    public String getDetails(DerivedDataFormRow row) {
        if (row.isCountFailed()) {
            return Helper.getTranslation("derivedData.countFailed");
        }
        List<String> details = new ArrayList<>();
        addDetail(details, "derivedData.count.degraded", row.getDegraded());
        addDetail(details, "derivedData.count.failed", row.getFailed());
        addDetail(details, "derivedData.count.missing", row.getMissing());
        addDetail(details, "derivedData.count.outdated", row.getOutdated());
        return String.join(", ", details);
    }

    private static void addDetail(List<String> details, String key, long count) {
        if (count > 0) {
            details.add(Helper.getTranslation(key, formatCount(count)));
        }
    }

    private static String formatCount(long count) {
        return NumberFormat.getIntegerInstance(LocaleHelper.getCurrentLocale()).format(count);
    }

    private static long getTotal(DerivedDataFormRow row) {
        return row.getOk() + row.getDegraded() + row.getFailed() + row.getMissing();
    }

    private static long getUpToDate(DerivedDataFormRow row) {
        return Math.max(0, row.getOk() + row.getDegraded() + row.getFailed() - row.getOutdated());
    }

    /**
     * Returns whether the job of a row is running or waiting to run.
     *
     * @param row
     *            the row
     * @return whether the job is busy
     */
    public boolean isBusy(DerivedDataFormRow row) {
        DerivedDataJob job = getJob(row);
        if (Objects.isNull(job)) {
            return false;
        }
        DerivedDataService service = getService();
        return service.isRunning(job) || service.isQueued(job)
                || (job instanceof DerivedTableJob tableJob && tableJob.isFullRebuildRequested());
    }

    /**
     * Returns whether something needs attention: rows failed, the counts could
     * not be read, or the last run of the job failed.
     *
     * @param row
     *            the row
     * @return whether there is a problem
     */
    public boolean isProblem(DerivedDataFormRow row) {
        if (row.isCountFailed() || row.getFailed() > 0) {
            return true;
        }
        JobStatus status = getStatus(row);
        return Objects.nonNull(status) && Objects.nonNull(status.lastFailure())
                && (Objects.isNull(status.lastSuccess()) || status.lastFailure().isAfter(status.lastSuccess()));
    }

    /**
     * Returns whether the data of a row is complete and up to date, and its job is
     * idle.
     *
     * @param row
     *            the row
     * @return whether everything is fine
     */
    public boolean isSuccess(DerivedDataFormRow row) {
        return !isBusy(row) && !isProblem(row) && row.getMissing() == 0 && row.getOutdated() == 0;
    }

    /**
     * Returns when the job of a row last succeeded and failed, with the error, for
     * a tooltip.
     *
     * @param row
     *            the row
     * @return translated text
     */
    public String getRunHistory(DerivedDataFormRow row) {
        List<String> lines = new ArrayList<>();
        String lastSuccess = getLastSuccess(row);
        if (!lastSuccess.isEmpty()) {
            lines.add(Helper.getTranslation("derivedData.lastSuccess") + ": " + lastSuccess);
        }
        String lastFailure = getLastFailure(row);
        if (!lastFailure.isEmpty()) {
            lines.add(Helper.getTranslation("derivedData.lastFailure") + ": " + lastFailure + " ("
                    + getLastError(row) + ")");
        }
        return String.join("\n", lines);
    }

    /**
     * Returns whether the current user may start checks and rebuilds.
     *
     * @return whether the user may change the derived data
     */
    public boolean isEditable() {
        return ServiceManager.getSecurityAccessService().hasAuthorityToEditIndex();
    }

    /**
     * Runs the job of a row as soon as the background thread is free.
     *
     * @param row
     *            the row
     */
    public void checkNow(DerivedDataFormRow row) {
        if (!isEditable()) {
            return;
        }
        DerivedDataJob job = getJob(row);
        if (Objects.nonNull(job)) {
            if (getService().runNow(job)) {
                Helper.setMessage("derivedData.checkQueued");
            } else {
                Helper.setMessage("derivedData.alreadyQueued");
            }
        }
    }

    /**
     * Derives all rows of a table again, in the background. The rows keep their
     * data until they are derived again, so searches keep working meanwhile.
     *
     * @param row
     *            the row
     */
    public void rebuildAll(DerivedDataFormRow row) {
        if (!isEditable()) {
            return;
        }
        if (getJob(row) instanceof DerivedTableJob tableJob) {
            logger.info("Full rebuild of {} requested by {}", tableJob.getName(),
                ServiceManager.getUserService().getCurrentUser().getFullName());
            tableJob.requestFullRebuild();
            getService().runNow(tableJob);
            Helper.setMessage("derivedData.rebuildQueued");
        }
    }

    /**
     * Returns what the job of a row is doing.
     *
     * @param row
     *            the row
     * @return translated state, or an empty string if it is waiting for its
     *         schedule
     */
    public String getJobState(DerivedDataFormRow row) {
        DerivedDataJob job = getJob(row);
        if (Objects.isNull(job)) {
            return "";
        }
        DerivedDataService service = getService();
        if (service.isRunning(job)) {
            String step = getStepText(service.getStep());
            long checked = service.getCheckedCount();
            if (checked > 0) {
                return Helper.getTranslation("derivedData.state.runningChecked", step, formatCount(checked),
                    formatCount(service.getProcessedCount()));
            }
            return Helper.getTranslation("derivedData.state.running", step, formatCount(service.getProcessedCount()));
        }
        if (service.isQueued(job)) {
            return Helper.getTranslation("derivedData.state.queued");
        }
        if (job instanceof DerivedTableJob tableJob && tableJob.isFullRebuildRequested()) {
            return Helper.getTranslation("derivedData.state.rebuildRequested");
        }
        return "";
    }

    /**
     * Returns when the last run of the job of a row succeeded.
     *
     * @param row
     *            the row
     * @return formatted time, or an empty string
     */
    public String getLastSuccess(DerivedDataFormRow row) {
        JobStatus status = getStatus(row);
        return Objects.nonNull(status) ? format(status.lastSuccess()) : "";
    }

    /**
     * Returns when the last run of the job of a row failed.
     *
     * @param row
     *            the row
     * @return formatted time, or an empty string
     */
    public String getLastFailure(DerivedDataFormRow row) {
        JobStatus status = getStatus(row);
        return Objects.nonNull(status) ? format(status.lastFailure()) : "";
    }

    /**
     * Returns the error of the last failed run of the job of a row.
     *
     * @param row
     *            the row
     * @return the error, or an empty string
     */
    public String getLastError(DerivedDataFormRow row) {
        JobStatus status = getStatus(row);
        return Objects.nonNull(status) ? Objects.toString(status.lastError(), "") : "";
    }

    /**
     * Returns the state of the background service. While it waits, the time of the
     * next scheduled check is shown, if there is one.
     *
     * @return translated state
     */
    public String getServiceState() {
        DerivedDataService service = getService();
        if (service.getPhase() == DerivedDataService.Phase.RUNNING) {
            return Helper.getTranslation("derivedData.service.running");
        }
        if (!service.isEnabled()) {
            return Helper.getTranslation("derivedData.service.disabled");
        }
        Instant nextRun = service.getNextScheduledRun();
        if (service.getPhase() == DerivedDataService.Phase.IDLE && Objects.nonNull(nextRun)) {
            return Helper.getTranslation("derivedData.service.idleUntil", format(nextRun));
        }
        return Helper.getTranslation("derivedData.service." + service.getPhase().name().toLowerCase());
    }


    private static String getStepText(String step) {
        String key = "derivedData.step." + step;
        String text = Helper.getTranslation(key);
        return key.equals(text) ? step : text;
    }

    private DerivedDataJob getJob(DerivedDataFormRow row) {
        List<DerivedDataJob> jobs = getService().getJobs();
        return row.getJobIndex() < jobs.size() ? jobs.get(row.getJobIndex()) : null;
    }

    private JobStatus getStatus(DerivedDataFormRow row) {
        List<JobStatus> statuses = getService().getJobStatuses();
        return row.getJobIndex() < statuses.size() ? statuses.get(row.getJobIndex()) : null;
    }

    private static String format(Instant instant) {
        return Objects.nonNull(instant) ? TIME_FORMAT.format(instant) : "";
    }

    private static DerivedDataService getService() {
        return DerivedDataService.getInstance();
    }
}
