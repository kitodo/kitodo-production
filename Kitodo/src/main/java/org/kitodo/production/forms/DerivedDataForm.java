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
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import jakarta.faces.view.ViewScoped;
import jakarta.inject.Named;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.data.database.enums.DerivationStatus;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.kitodo.production.helper.Helper;
import org.kitodo.production.helper.LocaleHelper;
import org.kitodo.production.services.ServiceManager;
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

    private List<TableRow> rows;
    private long lastRefresh;
    private boolean wasBusy;

    /**
     * The row counts of one table of derived data, or of another job.
     */
    public static class TableRow implements Serializable {
        private final int jobIndex;
        private final String label;
        private final boolean table;
        private long ok;
        private long degraded;
        private long failed;
        private long missing;
        private long outdated;
        private boolean countFailed;

        TableRow(int jobIndex, String label, boolean table) {
            this.jobIndex = jobIndex;
            this.label = label;
            this.table = table;
        }

        /**
         * Returns the position of the job in the list of jobs of the service.
         *
         * @return the position
         */
        public int getJobIndex() {
            return jobIndex;
        }

        /**
         * Returns the name to display.
         *
         * @return the name
         */
        public String getLabel() {
            return label;
        }

        /**
         * Returns whether the job keeps a table of derived data, so that there are row
         * counts and a full rebuild is possible.
         *
         * @return whether it is a table
         */
        public boolean isTable() {
            return table;
        }

        /**
         * Returns the number of rows that were derived completely.
         *
         * @return the number of rows
         */
        public long getOk() {
            return ok;
        }

        /**
         * Returns the number of rows that were derived incompletely, for example
         * because a file could not be read.
         *
         * @return the number of rows
         */
        public long getDegraded() {
            return degraded;
        }

        /**
         * Returns the number of rows whose last derivation failed.
         *
         * @return the number of rows
         */
        public long getFailed() {
            return failed;
        }

        /**
         * Returns the number of source rows that have no derived row yet.
         *
         * @return the number of rows
         */
        public long getMissing() {
            return missing;
        }

        /**
         * Returns the number of rows created by an older version of the derivation
         * logic, or marked for a full rebuild.
         *
         * @return the number of rows
         */
        public long getOutdated() {
            return outdated;
        }

        /**
         * Returns whether the counts could not be read.
         *
         * @return whether counting failed
         */
        public boolean isCountFailed() {
            return countFailed;
        }
    }

    /**
     * Returns the rows of the table, one per job. The counts are read on first
     * access.
     *
     * @return the rows
     */
    public List<TableRow> getRows() {
        if (Objects.isNull(rows)) {
            refresh();
        }
        return rows;
    }

    /**
     * Reads the row counts again.
     */
    public void refresh() {
        List<TableRow> newRows = new ArrayList<>();
        List<DerivedDataJob> jobs = getService().getJobs();
        for (int i = 0; i < jobs.size(); i++) {
            DerivedDataJob job = jobs.get(i);
            if (job instanceof DerivedTableJob tableJob) {
                DerivedDAO<?> dao = tableJob.getDao();
                TableRow row = new TableRow(i,
                        Helper.getTranslation("derivedData.table." + dao.getDerivation().getName()), true);
                try {
                    Map<DerivationStatus, Long> counts = dao.countByStatus();
                    row.ok = counts.getOrDefault(DerivationStatus.OK, 0L);
                    row.degraded = counts.getOrDefault(DerivationStatus.DEGRADED, 0L);
                    row.failed = counts.getOrDefault(DerivationStatus.FAILED, 0L);
                    row.missing = dao.countWithoutRow();
                    row.outdated = dao.countOutdated();
                } catch (DAOException | RuntimeException e) {
                    logger.error("Cannot count the rows of {}", job.getName(), e);
                    row.countFailed = true;
                }
                newRows.add(row);
            } else {
                newRows.add(new TableRow(i, job.getName(), false));
            }
        }
        rows = newRows;
        lastRefresh = System.nanoTime();
    }

    /**
     * Called regularly by the page. While a job runs, and once after it has
     * ended, the counts are read again, at most every
     * {@value #COUNT_INTERVAL_SECONDS} seconds.
     */
    public void poll() {
        boolean busy = false;
        for (TableRow row : getRows()) {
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
    public int getProgress(TableRow row) {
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
    public String getCountText(TableRow row) {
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
    public String getDetails(TableRow row) {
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

    private static long getTotal(TableRow row) {
        return row.getOk() + row.getDegraded() + row.getFailed() + row.getMissing();
    }

    private static long getUpToDate(TableRow row) {
        return Math.max(0, row.getOk() + row.getDegraded() + row.getFailed() - row.getOutdated());
    }

    /**
     * Returns whether the job of a row is running or waiting to run.
     *
     * @param row
     *            the row
     * @return whether the job is busy
     */
    public boolean isBusy(TableRow row) {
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
    public boolean isProblem(TableRow row) {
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
    public boolean isSuccess(TableRow row) {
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
    public String getRunHistory(TableRow row) {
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
    public void checkNow(TableRow row) {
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
    public void rebuildAll(TableRow row) {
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
    public String getJobState(TableRow row) {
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
    public String getLastSuccess(TableRow row) {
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
    public String getLastFailure(TableRow row) {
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
    public String getLastError(TableRow row) {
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

    private DerivedDataJob getJob(TableRow row) {
        List<DerivedDataJob> jobs = getService().getJobs();
        return row.getJobIndex() < jobs.size() ? jobs.get(row.getJobIndex()) : null;
    }

    private JobStatus getStatus(TableRow row) {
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
