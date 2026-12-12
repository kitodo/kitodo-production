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

package org.kitodo.production.services.derived;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.config.ConfigCore;
import org.kitodo.config.enums.ParameterCore;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivedDAO;
import org.kitodo.data.database.persistence.DerivedDataRegistry;
import org.kitodo.data.database.persistence.InnoDbStatus;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;

/**
 * Keeps derived data up to date in the background. It runs a list of
 * {@link DerivedDataJob}s with Spring's {@link ThreadPoolTaskScheduler} in one
 * background thread: every job once at startup, and then each on its own cron
 * schedule, one job at a time.
 *
 * <p>
 * An error in a job, including an {@link Error} like {@link OutOfMemoryError},
 * ends only that run of the job: it is logged, recorded in the job's status,
 * and the job runs again on its schedule. A job that hangs, for example on a
 * network drive that does not respond, is shown by the start time of its
 * current step.
 *
 * <p>
 * Every table of derived data in the {@link DerivedDataRegistry} gets a
 * {@link DerivedTableJob} with the schedule
 * {@code derivedData.rebuild.schedule.cron}. Other jobs can be added
 * with {@link #addJob(DerivedDataJob)} before the service is started.
 *
 * <p>
 * Saving source data updates the derived data immediately; the jobs catch up on
 * everything else, such as missing rows, rows of an older version, failed or
 * degraded rows, and changes made outside of Kitodo.
 *
 * <p>
 * Administrators can also run a job at once, or request a full rebuild of a
 * table, see {@link #runNow(DerivedDataJob)}. This also works when the
 * background rebuild is switched off; then jobs run only on request.
 *
 * <p>
 * The jobs work in steps, each with short transactions, and pause after each
 * step in proportion to how long the step took (see
 * {@code derivedData.rebuild.ingest.load}), so that other requests are still
 * served quickly. The service is enabled by default and can be switched off
 * with {@code derivedData.rebuild.enabled=false} in kitodo_config.properties.
 */
public class DerivedDataService {
    private static final Logger logger = LogManager.getLogger(DerivedDataService.class);

    private static final DerivedDataService instance = new DerivedDataService();

    /**
     * States of the background service.
     */
    public enum Phase {
        NOT_STARTED,
        RUNNING,
        IDLE,
        FINISHED,
        STOPPED
    }

    /**
     * Outcome of the runs of a job, for status displays.
     *
     * @param name
     *            name of the job
     * @param lastSuccess
     *            when the last successful run ended, or {@code null}
     * @param lastFailure
     *            when the last failed run ended, or {@code null}
     * @param lastError
     *            error of the last failed run, or {@code null}
     */
    public record JobStatus(String name, Instant lastSuccess, Instant lastFailure, String lastError) {
    }

    private final List<DerivedDataJob> additionalJobs = new CopyOnWriteArrayList<>();
    private final Map<DerivedDataJob, JobStatus> statuses = new ConcurrentHashMap<>();
    private final AtomicInteger pendingStartupRuns = new AtomicInteger();
    private final Set<DerivedDataJob> queued = ConcurrentHashMap.newKeySet();
    private final Map<DerivedDataJob, Instant> nextRuns = new ConcurrentHashMap<>();
    private volatile List<DerivedDataJob> jobs = List.of();
    private volatile Phase phase = Phase.NOT_STARTED;
    private volatile DerivedDataJob currentJob;
    private volatile DerivedDataJobContext currentContext;
    private volatile boolean anyScheduled;
    private ThreadPoolTaskScheduler scheduler;
    private int batchSize;
    private int load;
    private int checkThreads;
    private int checkTimeoutSeconds;

    DerivedDataService() {
    }

    /**
     * Returns the instance.
     *
     * @return the instance
     */
    public static DerivedDataService getInstance() {
        return instance;
    }

    /**
     * Initializes the derived data at application startup.
     */
    public static void initialize() {
        instance.startIfEnabled();
        CompletableFuture.runAsync(() -> {
            instance.warnIfBufferPoolTooSmall();
            instance.warnIfBuiltInStopwordsUsed();
        });
    }

    /**
     * Adds a job. Jobs added after the service was started run from its next start.
     *
     * @param job
     *            the job
     */
    public void addJob(DerivedDataJob job) {
        additionalJobs.add(job);
    }

    /**
     * Returns whether the background rebuild is switched on in the configuration.
     *
     * @return whether jobs run at startup and on their schedule
     */
    public boolean isEnabled() {
        return ConfigCore.getBooleanParameterOrDefaultValue(ParameterCore.DERIVED_DATA_REBUILD_ENABLED);
    }

    /**
     * Compares the buffer pool of the database with the size of the derived
     * tables.
     *
     * @return the comparison, or empty if the database is not MariaDB or MySQL
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public Optional<BufferPoolCheck> checkBufferPool() throws DAOException {
        OptionalLong bufferPoolSize = InnoDbStatus.getBufferPoolSize();
        if (bufferPoolSize.isEmpty()) {
            return Optional.empty();
        }
        long derivedDataSize = 0;
        for (DerivedDAO<?> dao : DerivedDataRegistry.getAll()) {
            derivedDataSize += InnoDbStatus.getTableSize(dao.getTableName()).orElse(0);
        }
        return Optional.of(new BufferPoolCheck(bufferPoolSize.getAsLong(), derivedDataSize));
    }

    /**
     * Logs a warning if the buffer pool of the database is too small for fast
     * searches. Problems reading the sizes are logged, but do not stop anything.
     */
    public void warnIfBufferPoolTooSmall() {
        try {
            Optional<BufferPoolCheck> check = checkBufferPool();
            if (check.isPresent() && check.get().isTooSmall()) {
                logger.warn("The InnoDB buffer pool of the database ({}) is smaller than the search data ({}). "
                        + "Searches with many hits may be slow. Set innodb_buffer_pool_size to at least {}.",
                    BufferPoolCheck.formatSize(check.get().bufferPoolSize(), Locale.ENGLISH),
                    BufferPoolCheck.formatSize(check.get().derivedDataSize(), Locale.ENGLISH),
                    BufferPoolCheck.formatSize(check.get().getRecommendedSize(), Locale.ENGLISH));
            }
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot compare the buffer pool of the database with the size of the search data: {}",
                e.getMessage());
        }
    }

    /**
     * Returns whether the database leaves out common words, such as "the" or
     * "und", when it builds a fulltext index, so that these words cannot be found.
     * See {@link InnoDbStatus#usesBuiltInStopwords()}.
     *
     * @return whether the built-in stopword list is used, or empty if the
     *         database is not MariaDB or MySQL
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public Optional<Boolean> checkStopwords() throws DAOException {
        return InnoDbStatus.usesBuiltInStopwords();
    }

    /**
     * Returns whether a derived table has fewer rows than its source table, for
     * example if the derived data has not been built yet after an update. Then
     * searches do not find all objects.
     *
     * @return whether source rows have no derived row
     * @throws DAOException
     *             if the database cannot be accessed
     */
    public boolean hasMissingRows() throws DAOException {
        for (DerivedDAO<?> dao : DerivedDataRegistry.getAll()) {
            long missing = dao.countWithoutRow();
            if (missing > 0) {
                logger.warn("{} rows of {} are missing", missing, dao.getTableName());
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the names of the derived tables, for example to name them in
     * instructions for administrators.
     *
     * @return comma-separated table names
     */
    public String getDerivedTableNames() {
        return DerivedDataRegistry.getAll().stream().map(DerivedDAO::getTableName)
                .collect(Collectors.joining(", "));
    }

    /**
     * Logs a warning if the database uses its built-in stopword list for
     * fulltext indexes. Problems reading the setting are logged, but do not stop
     * anything.
     */
    public void warnIfBuiltInStopwordsUsed() {
        try {
            if (checkStopwords().orElse(false)) {
                logger.warn("The database leaves out common words such as \"the\", \"for\" or \"und\" from the "
                        + "fulltext index (innodb_ft_enable_stopword is on), so searches for them find nothing. "
                        + "Set innodb_ft_enable_stopword=OFF in the database configuration, then rebuild the "
                        + "fulltext index with OPTIMIZE TABLE {}. \"Rebuild all\" in Kitodo does not change "
                        + "the index.", getDerivedTableNames());
            }
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot read the stopword setting of the database: {}", e.getMessage());
        }
    }

    /**
     * Passes the options for reading files to the derivations, and starts the
     * background service, if it is enabled in the configuration and not already
     * running.
     */
    public synchronized void startIfEnabled() {
        applyIngestOptions();
        if (!isEnabled()) {
            logger.info("Background rebuild of derived data is switched off");
            return;
        }
        if (Objects.nonNull(scheduler)) {
            return;
        }
        CronExpression checkSchedule = parseSchedule(
            ConfigCore.getParameterOrDefaultValue(ParameterCore.DERIVED_DATA_REBUILD_SCHEDULE_CRON));
        boolean atStartup = ConfigCore.getBooleanParameterOrDefaultValue(
            ParameterCore.DERIVED_DATA_REBUILD_STARTUP_ENABLED);
        boolean scheduled = ConfigCore.getBooleanParameterOrDefaultValue(
            ParameterCore.DERIVED_DATA_REBUILD_SCHEDULE_ENABLED);
        logger.info("Background rebuild of derived data: check at startup {}, regular checks {}",
            atStartup ? "on" : "off", scheduled ? "on" : "off");
        start(createJobs(checkSchedule), atStartup, scheduled);
    }

    /**
     * Runs a job as soon as the background thread is free. If the job is already
     * waiting to run, nothing happens. If the background rebuild is switched off,
     * the background thread is started for jobs on request only.
     *
     * @param job
     *            one of the jobs returned by {@link #getJobs()}
     * @return whether the job was queued; {@code false} if it was already waiting,
     *         or if the service was stopped
     */
    public synchronized boolean runNow(DerivedDataJob job) {
        if (phase == Phase.STOPPED) {
            return false;
        }
        if (Objects.isNull(scheduler)) {
            start(getJobs(), false, false);
        }
        if (!jobs.contains(job) || !queued.add(job)) {
            return false;
        }
        scheduler.execute(() -> {
            queued.remove(job);
            runJob(job);
            updateIdlePhase();
        });
        return true;
    }

    /**
     * Returns the jobs. If the service has not been started, these are the jobs it
     * would run, without schedule.
     *
     * @return the jobs
     */
    public synchronized List<DerivedDataJob> getJobs() {
        if (jobs.isEmpty() && Objects.isNull(scheduler)) {
            jobs = createJobs(null);
        }
        return jobs;
    }

    /**
     * Returns whether a job is running now.
     *
     * @param job
     *            the job
     * @return whether it is running
     */
    public boolean isRunning(DerivedDataJob job) {
        return phase == Phase.RUNNING && currentJob == job;
    }

    /**
     * Returns whether a job is waiting to run on request.
     *
     * @param job
     *            the job
     * @return whether it is waiting
     */
    public boolean isQueued(DerivedDataJob job) {
        return queued.contains(job);
    }

    /**
     * Passes the options for reading external data to all derivations. This is
     * done even if the background rebuild is switched off, as the options also
     * apply when processes are saved.
     */
    private static void applyIngestOptions() {
        int threads = ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVED_DATA_REBUILD_INGEST_THREADS);
        int timeoutSeconds = ConfigCore.getIntParameterOrDefaultValue(
            ParameterCore.DERIVED_DATA_REBUILD_INGEST_TIMEOUT);
        for (DerivedDAO<?> dao : DerivedDataRegistry.getAll()) {
            dao.getDerivation().setIngestOptions(threads, timeoutSeconds);
        }
    }

    private List<DerivedDataJob> createJobs(CronExpression checkSchedule) {
        List<DerivedDataJob> allJobs = new ArrayList<>();
        for (DerivedDAO<?> dao : DerivedDataRegistry.getAll()) {
            allJobs.add(new DerivedTableJob(dao, checkSchedule));
        }
        allJobs.addAll(additionalJobs);
        return allJobs;
    }

    private void start(List<DerivedDataJob> jobsToRun, boolean runAtStartup, boolean scheduled) {
        start(jobsToRun,
            ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVED_DATA_REBUILD_INGEST_BATCH),
            ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVED_DATA_REBUILD_INGEST_LOAD),
            ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVED_DATA_REBUILD_CHECK_THREADS),
            ConfigCore.getIntParameterOrDefaultValue(
                ParameterCore.DERIVED_DATA_REBUILD_CHECK_TIMEOUT),
            runAtStartup, scheduled);
    }

    /**
     * Starts the given jobs: each once now, in the given order, and then on its
     * schedule.
     */
    synchronized void start(List<DerivedDataJob> jobsToRun, int batchSize, int load, int checkThreads,
            int checkTimeoutSeconds) {
        start(jobsToRun, batchSize, load, checkThreads, checkTimeoutSeconds, true, true);
    }

    /**
     * Starts the background thread for the given jobs. If {@code runAtStartup} is
     * set, each job runs once now, in the given order. If {@code scheduled} is
     * set, each job with a schedule runs on it. Jobs can always be run on request.
     */
    synchronized void start(List<DerivedDataJob> jobsToRun, int batchSize, int load, int checkThreads,
            int checkTimeoutSeconds, boolean runAtStartup, boolean scheduled) {
        this.batchSize = batchSize;
        this.load = load;
        this.checkThreads = checkThreads;
        this.checkTimeoutSeconds = checkTimeoutSeconds;
        this.jobs = List.copyOf(jobsToRun);
        ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
        taskScheduler.setPoolSize(1);
        taskScheduler.setThreadNamePrefix("DerivedData-");
        taskScheduler.setDaemon(true);
        taskScheduler.setThreadPriority(Thread.MIN_PRIORITY);
        taskScheduler.setWaitForTasksToCompleteOnShutdown(false);
        taskScheduler.setAwaitTerminationSeconds(10);
        // last line of defense; runJob() handles all errors itself
        taskScheduler.setErrorHandler(error -> logger.error("Unexpected error in background job", error));
        taskScheduler.initialize();
        scheduler = taskScheduler;
        nextRuns.clear();
        anyScheduled = scheduled && jobs.stream().anyMatch(job -> Objects.nonNull(job.getSchedule()));
        if (!runAtStartup) {
            phase = Phase.IDLE;
        } else {
            phase = Phase.RUNNING;
            pendingStartupRuns.set(jobs.size());
            for (DerivedDataJob job : jobs) {
                taskScheduler.execute(() -> {
                    runJob(job);
                    pendingStartupRuns.decrementAndGet();
                    updateIdlePhase();
                });
            }
        }
        if (!scheduled) {
            return;
        }
        for (DerivedDataJob job : jobs) {
            if (Objects.nonNull(job.getSchedule())) {
                taskScheduler.schedule(() -> {
                    runJob(job);
                    updateIdlePhase();
                }, triggerFor(job));
            }
        }
    }

    /**
     * Returns a trigger for the schedule of a job. The next time is computed when
     * the previous run has ended, so a run that takes longer than the interval
     * skips the missed times instead of catching up on them. The next time is
     * also kept for status displays.
     */
    private Trigger triggerFor(DerivedDataJob job) {
        CronExpression schedule = job.getSchedule();
        return triggerContext -> {
            ZonedDateTime next = schedule.next(ZonedDateTime.now());
            if (Objects.isNull(next)) {
                nextRuns.remove(job);
                return null;
            }
            nextRuns.put(job, next.toInstant());
            if (logger.isDebugEnabled()) {
                long seconds = (Math.max(0, Duration.between(ZonedDateTime.now(), next).toMillis()) + 999) / 1000;
                logger.debug("Next run of {} in {}s, at {}", job.getName(), seconds,
                    next.toLocalDateTime().withNano(0));
            }
            return next.toInstant();
        };
    }

    /**
     * Parses a cron schedule. An empty schedule means to run only at startup. An
     * invalid schedule is logged, and then the job also runs only at startup.
     *
     * @param expression
     *            cron expression from the configuration
     * @return the schedule, or {@code null}
     */
    static CronExpression parseSchedule(String expression) {
        if (StringUtils.isBlank(expression)) {
            return null;
        }
        try {
            return CronExpression.parse(expression.trim());
        } catch (IllegalArgumentException e) {
            logger.error("Invalid cron expression \"{}\" ({}). The derived data is only checked at startup.",
                expression, e.getMessage());
            return null;
        }
    }

    /**
     * Returns how long to wait for the next scheduled run.
     *
     * @param schedule
     *            the schedule
     * @param now
     *            current time
     * @return the wait, or {@code null} if there is no next time
     */
    static Duration timeToNextCheck(CronExpression schedule, LocalDateTime now) {
        LocalDateTime next = schedule.next(now);
        return Objects.nonNull(next) ? Duration.between(now, next) : null;
    }

    /**
     * Stops the background service. A running job is interrupted, and waited for a
     * short time.
     */
    public synchronized void stop() {
        if (Objects.isNull(scheduler)) {
            return;
        }
        scheduler.shutdown();
        scheduler = null;
        nextRuns.clear();
        phase = Phase.STOPPED;
        logger.info("Background rebuild of derived data stopped");
    }

    /**
     * Returns the state of the service.
     *
     * @return the state
     */
    public Phase getPhase() {
        return phase;
    }

    /**
     * Returns when the next scheduled run of any job starts, or {@code null} if no
     * run is scheduled. While a job runs, its next time is only computed when the
     * run has ended.
     *
     * @return time of the next scheduled run, or {@code null}
     */
    public Instant getNextScheduledRun() {
        Instant now = Instant.now();
        return nextRuns.values().stream().filter(next -> next.isAfter(now)).min(Instant::compareTo).orElse(null);
    }

    /**
     * Returns the name of the job that is running, or ran last.
     *
     * @return the name, or an empty string
     */
    public String getCurrentJobName() {
        DerivedDataJob job = currentJob;
        return Objects.nonNull(job) ? job.getName() : "";
    }

    /**
     * Returns the step of the job that is running, or ran last.
     *
     * @return the step, or an empty string
     */
    public String getStep() {
        DerivedDataJobContext context = currentContext;
        return Objects.nonNull(context) ? context.getStep() : "";
    }

    /**
     * Returns when the current step of the running job started. If this is long
     * ago, the job may hang.
     *
     * @return start of the step, or {@code null} if no job ran yet
     */
    public Instant getStepSince() {
        DerivedDataJobContext context = currentContext;
        return Objects.nonNull(context) ? context.getStepSince() : null;
    }

    /**
     * Returns the number of rows processed by the job that is running, or ran last.
     *
     * @return number of rows
     */
    public long getProcessedCount() {
        DerivedDataJobContext context = currentContext;
        return Objects.nonNull(context) ? context.getProcessedCount() : 0;
    }

    /**
     * Returns the number of rows checked by the job that is running, or ran last.
     *
     * @return number of rows
     */
    public long getCheckedCount() {
        DerivedDataJobContext context = currentContext;
        return Objects.nonNull(context) ? context.getCheckedCount() : 0;
    }

    /**
     * Returns the outcome of the runs of all jobs, in the order of the jobs.
     *
     * @return the status of each job
     */
    public List<JobStatus> getJobStatuses() {
        List<JobStatus> result = new ArrayList<>();
        for (DerivedDataJob job : jobs) {
            result.add(statuses.getOrDefault(job, new JobStatus(job.getName(), null, null, null)));
        }
        return result;
    }

    /**
     * Runs one job. Every error ends only this run of the job: it is logged and
     * recorded in the status of the job.
     */
    private void runJob(DerivedDataJob job) {
        phase = Phase.RUNNING;
        currentJob = job;
        DerivedDataJobContext context = new DerivedDataJobContext(batchSize, load, checkThreads, checkTimeoutSeconds);
        currentContext = context;
        long start = System.nanoTime();
        JobStatus previous = statuses.getOrDefault(job, new JobStatus(job.getName(), null, null, null));
        try {
            job.run(context);
            statuses.put(job,
                new JobStatus(job.getName(), Instant.now(), previous.lastFailure(), previous.lastError()));
            logger.info("{} checked in {}s: {} rows checked, {} rows updated", StringUtils.capitalize(job.getName()),
                TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start), context.getCheckedCount(),
                context.getProcessedCount());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable e) {
            // every error, also an Error, must end only this run, not the background
            // service
            statuses.put(job, new JobStatus(job.getName(), previous.lastSuccess(), Instant.now(),
                    e.getClass().getSimpleName() + ": " + e.getMessage()));
            logger.error("Background rebuild of {} failed; it runs again on its schedule", job.getName(), e);
        }
    }

    private void updateIdlePhase() {
        if (phase == Phase.STOPPED) {
            return;
        }
        phase = !anyScheduled && pendingStartupRuns.get() == 0 ? Phase.FINISHED : Phase.IDLE;
    }
}
