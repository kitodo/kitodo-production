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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.kitodo.config.ConfigCore;
import org.kitodo.config.KitodoConfig;
import org.kitodo.config.enums.ParameterCore;
import org.kitodo.data.database.derivation.DerivationEngine;
import org.kitodo.data.database.exceptions.DAOException;
import org.kitodo.data.database.persistence.DerivationRegistry;
import org.kitodo.data.database.persistence.InnoDbStatus;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;

/**
 * Keeps derivation data up to date in the background. It runs a list of
 * {@link DerivationJob}s with Spring's {@link ThreadPoolTaskScheduler} in one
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
 * Every derivation in the {@link DerivationRegistry} gets a
 * {@link EngineDerivationJob} with the schedule
 * {@code derivation.background.schedule.cron}, or its own schedule
 * {@code derivation.<name of the derivation>.schedule.cron}, if set. Other
 * jobs can be added with {@link #addJob(DerivationJob)} before the service is
 * started.
 *
 * <p>
 * Saving a single source row updates its derivation data synchronously. Changes of
 * many source rows, such as renaming a project, only mark the rows as stale
 * (see {@link DerivationRegistry}); the job of the derivation then derives them,
 * right away or at its next scheduled run, as set by
 * {@code derivation.changes.startImmediately}. The jobs also catch up on
 * everything else, such as missing rows, rows of an older version, failed or
 * degraded rows, and changes made outside of Kitodo.
 *
 * <p>
 * Administrators can also run a job at once, fast or slow, or request a full
 * rebuild of the data of a derivation, see {@link #runNow(DerivationJob, DerivationRunRequest)},
 * and cancel the running job, see {@link #cancelJob(DerivationJob)}. Without a
 * check at startup and without a schedule, jobs run only on request and for
 * changes.
 *
 * <p>
 * The jobs work in steps, each with short transactions, and pause after each
 * step in proportion to how long the step took (see
 * {@code derivation.background.slowMode.load}), so that other requests are still
 * served quickly. The automatic checks are switched off with
 * {@code derivation.background.runAtStartup=false} and an empty
 * {@code derivation.background.schedule.cron} in kitodo_config.properties.
 */
public class DerivationService {
    private static final Logger logger = LogManager.getLogger(DerivationService.class);

    private static final DerivationService instance = new DerivationService();

    private final List<DerivationJob> additionalJobs = new CopyOnWriteArrayList<>();
    private final Map<DerivationJob, DerivationJobStatus> jobStatuses = new ConcurrentHashMap<>();
    private final AtomicInteger pendingStartupRuns = new AtomicInteger();
    private final Map<DerivationJob, DerivationRunRequest> queuedRunRequests = new ConcurrentHashMap<>();
    private final Map<DerivationJob, Instant> nextScheduledRuns = new ConcurrentHashMap<>();
    private volatile List<DerivationJob> jobs = List.of();
    private volatile DerivationServicePhase phase = DerivationServicePhase.NOT_STARTED;
    private volatile DerivationJob currentJob;
    private volatile DerivationJobContext currentJobContext;
    private volatile boolean anyScheduled;
    private ThreadPoolTaskScheduler scheduler;

    /**
     * Number of rows derived in one step, from
     * {@code derivation.background.batchSize}.
     */
    private int configuredBatchSize;

    /**
     * Share of the time, in percent, that a slow run works, from
     * {@code derivation.background.slowMode.load}.
     */
    private int configuredSlowModeLoad;

    /**
     * Number of threads that check meta.xml modification times in parallel, from
     * {@code derivation.metaXml.check.threads}.
     */
    private int configuredCheckThreads;

    /**
     * Seconds to wait for the checks of one chunk of meta.xml files, from
     * {@code derivation.metaXml.check.timeoutSeconds}.
     */
    private int configuredCheckTimeoutSeconds;

    /**
     * Whether rows marked as stale by a change start their job right away, from
     * {@code derivation.changes.startImmediately}.
     */
    private volatile boolean configuredStartImmediately = true;

    DerivationService() {
    }

    /**
     * Returns the single instance of the service.
     *
     * @return the instance
     */
    public static DerivationService getInstance() {
        return instance;
    }

    /**
     * Starts the background service as configured at application startup, and
     * the counts for the search index notice shown to users, and logs warnings
     * about the database configuration, such as a too small buffer pool.
     */
    public static void initialize() {
        SearchIndexHealthMonitor.getInstance().start();
        instance.startFromConfiguration();
        CompletableFuture.runAsync(() -> {
            instance.warnIfBufferPoolTooSmall();
            instance.warnIfBuiltInStopwordsUsed();
        });
    }

    /**
     * Adds a job of another kind than {@link EngineDerivationJob}, which every
     * derivation gets automatically. Jobs added after the service was
     * started run from its next start.
     *
     * @param job
     *            the job
     */
    public void addJob(DerivationJob job) {
        additionalJobs.add(job);
    }

    /**
     * Compares the buffer pool of the database with the size of the
     * derivation tables.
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
        long derivationDataSize = 0;
        for (String tableName : getDerivedTableNameList()) {
            derivationDataSize += InnoDbStatus.getTableSize(tableName).orElse(0);
        }
        return Optional.of(new BufferPoolCheck(bufferPoolSize.getAsLong(), derivationDataSize));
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
                    BufferPoolCheck.formatSize(check.get().derivationDataSize(), Locale.ENGLISH),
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
     * Returns whether a derivation lacks the data of more sources than users
     * may log in with, for example if the derivation data has not been built yet
     * after an update. Then searches miss a large part of the objects. The
     * share of the sources that may have no derivation data is set with
     * {@code derivation.login.maxMissingPercent}. A few missing rows are normal,
     * as rows are derived after their source row has been saved.
     *
     * @return whether more rows are missing than allowed at login
     * @throws DAOException
     *             if the derivation data cannot be counted
     */
    public boolean hasMoreMissingRowsThanAllowedAtLogin() throws DAOException {
        return hasMoreMissingRowsThanPercent(ConfigCore.getIntParameterOrDefaultValue(
            ParameterCore.DERIVATION_LOGIN_MAX_MISSING_PERCENT));
    }

    /**
     * Returns whether a derivation lacks the data of more than the given share
     * of its sources.
     *
     * @param maxMissingPercent
     *            share of the source rows that may have no derived row, in
     *            percent; values below 0 count as 0, values above 100 as 100
     * @return whether more rows are missing
     * @throws DAOException
     *             if the derivation data cannot be counted
     */
    public boolean hasMoreMissingRowsThanPercent(int maxMissingPercent) throws DAOException {
        int allowedPercent = Math.max(0, Math.min(100, maxMissingPercent));
        for (DerivationEngine<?> engine : DerivationRegistry.getDerivations().getAllEngines()) {
            long sourceRows = engine.countSources();
            long missing = engine.countSourcesWithoutOutput();
            if (missing * 100 > sourceRows * allowedPercent) {
                logger.warn("{} data of {} of {} sources is missing, more than the allowed {} percent",
                    StringUtils.capitalize(engine.getName()), missing, sourceRows, allowedPercent);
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
        return String.join(", ", getDerivedTableNameList());
    }

    /**
     * Returns the names of the database tables in which the derivations store
     * their outputs.
     */
    private static List<String> getDerivedTableNameList() {
        List<String> tableNames = new ArrayList<>();
        for (DerivationEngine<?> engine : DerivationRegistry.getDerivations().getAllEngines()) {
            tableNames.addAll(engine.getDerivation().getOutputTableNames());
        }
        return tableNames;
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
                        + "fulltext index with OPTIMIZE TABLE {}, or with \"Optimize\" in Kitodo.",
                    getDerivedTableNames());
            }
        } catch (DAOException | RuntimeException e) {
            logger.warn("Cannot read the stopword setting of the database: {}", e.getMessage());
        }
    }

    /**
     * Passes the options for reading files to the derivations, and starts the
     * background service as configured, if it is not already running: with a
     * check at startup and on the schedule, if set, and always for requests and
     * changes.
     */
    public synchronized void startFromConfiguration() {
        applyIngestOptions();
        applyUpdateOptions();
        if (Objects.nonNull(scheduler)) {
            return;
        }
        CronExpression checkSchedule = parseSchedule(
            ConfigCore.getParameterOrDefaultValue(ParameterCore.DERIVATION_BACKGROUND_SCHEDULE_CRON));
        boolean atStartup = ConfigCore.getBooleanParameterOrDefaultValue(
            ParameterCore.DERIVATION_BACKGROUND_RUN_AT_STARTUP);
        CronExpression optimizationSchedule = parseSchedule(ConfigCore
                .getParameterOrDefaultValue(ParameterCore.DERIVATION_BACKGROUND_OPTIMIZE_SCHEDULE_CRON));
        List<DerivationJob> allJobs = createAllJobs(checkSchedule, optimizationSchedule, true);
        boolean scheduled = allJobs.stream().anyMatch(job -> Objects.nonNull(job.getSchedule()));
        logger.info("Background job for derivation data: check at startup {}, regular checks {}, regular "
                + "optimization {}",
            atStartup ? "on" : "off", scheduled ? "on" : "off", Objects.nonNull(optimizationSchedule) ? "on" : "off");
        if (!configuredStartImmediately && !scheduled) {
            logger.warn("Derivation data of changes of more than {} rows is only updated when an administrator "
                    + "starts a check, as there are no regular checks "
                    + "(derivation.changes.startImmediately=false)",
                DerivationRegistry.getDerivations().getSynchronousLimit());
        }
        scheduleJobs(allJobs, atStartup, true);
    }

    /**
     * Runs a full check of a job, pausing after each step, as soon as the
     * background thread is free. See
     * {@link #runNow(DerivationJob, DerivationRunRequest)}.
     *
     * @param job
     *            one of the jobs returned by {@link #getJobs()}
     * @return whether the job was queued
     */
    public boolean runNow(DerivationJob job) {
        return runNow(job, DerivationRunRequest.SCHEDULED);
    }

    /**
     * Runs a job as soon as the background thread is free. If the job is already
     * waiting to run, the requests are combined: the run does what both requested,
     * and works fast if one of them asked for it. If the service has not been
     * started yet, the background thread is started for jobs on request only.
     *
     * @param job
     *            one of the jobs returned by {@link #getJobs()}
     * @param request
     *            speed and scope of the run
     * @return whether the job was queued; {@code false} if it was already waiting,
     *         or if the service was stopped
     */
    public synchronized boolean runNow(DerivationJob job, DerivationRunRequest request) {
        if (phase == DerivationServicePhase.STOPPED) {
            return false;
        }
        if (Objects.isNull(scheduler)) {
            scheduleJobs(getJobs(), false, false);
        }
        if (!jobs.contains(job)) {
            return false;
        }
        DerivationRunRequest waiting = queuedRunRequests.get(job);
        if (Objects.nonNull(waiting)) {
            queuedRunRequests.put(job, waiting.mergeWith(request));
            return false;
        }
        queuedRunRequests.put(job, request);
        scheduler.execute(() -> {
            DerivationRunRequest queuedRequest = takeQueuedRunRequest(job);
            if (Objects.nonNull(queuedRequest)) {
                runJob(job, queuedRequest);
            }
            updateIdlePhase();
        });
        return true;
    }

    /**
     * Removes and returns the run request waiting for a job, or {@code null}.
     */
    private synchronized DerivationRunRequest takeQueuedRunRequest(DerivationJob job) {
        return queuedRunRequests.remove(job);
    }

    /**
     * Cancels a job: the run in progress ends at its next pause, and a waiting run
     * does not start. Scheduled runs are not affected. What the job has derived so
     * far is kept; rows it has not derived yet are derived in its next run.
     *
     * @param job
     *            the job
     * @return whether a running or waiting run was cancelled
     */
    public synchronized boolean cancelJob(DerivationJob job) {
        boolean cancelled = Objects.nonNull(queuedRunRequests.remove(job));
        DerivationJobContext context = currentJobContext;
        if (isRunning(job) && Objects.nonNull(context)) {
            context.cancelRun();
            cancelled = true;
        }
        return cancelled;
    }

    /**
     * Changes the speed of the running job, for example to finish a long rebuild
     * faster when the users have left.
     *
     * @param job
     *            the job
     * @param speed
     *            the new speed
     * @return whether the job was running
     */
    public boolean setJobSpeed(DerivationJob job, DerivationSpeed speed) {
        DerivationJobContext context = currentJobContext;
        if (!isRunning(job) || Objects.isNull(context)) {
            return false;
        }
        context.setSpeed(speed);
        return true;
    }

    /**
     * Returns the speed of the run in progress, or of the last run.
     *
     * @return the speed, or {@code null} if no job ran yet
     */
    public DerivationSpeed getCurrentRunSpeed() {
        DerivationJobContext context = currentJobContext;
        return Objects.nonNull(context) ? context.getSpeed() : null;
    }

    /**
     * Returns the jobs. If the service has not been started, these are the jobs it
     * would run, without schedule.
     *
     * @return the jobs
     */
    public synchronized List<DerivationJob> getJobs() {
        if (jobs.isEmpty() && Objects.isNull(scheduler)) {
            jobs = createAllJobs(null, null, false);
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
    public boolean isRunning(DerivationJob job) {
        return phase == DerivationServicePhase.RUNNING && currentJob == job;
    }

    /**
     * Returns whether a job is waiting to run on request.
     *
     * @param job
     *            the job
     * @return whether it is waiting
     */
    public boolean isQueued(DerivationJob job) {
        return queuedRunRequests.containsKey(job);
    }

    /**
     * Passes the options for reading meta.xml files to the derivations that
     * read them. They also apply when processes are saved.
     */
    private static void applyIngestOptions() {
        int threads = ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVATION_META_XML_READ_THREADS);
        int timeoutSeconds = ConfigCore.getIntParameterOrDefaultValue(
            ParameterCore.DERIVATION_META_XML_READ_TIMEOUT_SECONDS);
        for (DerivationEngine<?> engine : DerivationRegistry.getDerivations().getAllEngines()) {
            engine.getDerivation().setMetaXmlReadOptions(threads, timeoutSeconds);
        }
    }

    /**
     * Passes the threshold for synchronous updates to the registry, and lets it
     * report rows marked as stale, so that their job is started right away, if
     * configured.
     */
    private void applyUpdateOptions() {
        DerivationRegistry derivations = DerivationRegistry.getDerivations();
        derivations.setSynchronousLimit(
            ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVATION_CHANGES_SYNCHRONOUS_LIMIT));
        configuredStartImmediately = ConfigCore.getBooleanParameterOrDefaultValue(
            ParameterCore.DERIVATION_CHANGES_START_IMMEDIATELY);
        derivations.setBackgroundUpdateListener(this::sourcesMarkedStale);
    }

    /**
     * Called when sources of a derivation were marked as stale. Starts the job
     * of the derivation for pending sources, if configured; otherwise, its
     * next scheduled run derives them.
     */
    void sourcesMarkedStale(DerivationEngine<?> engine) {
        if (!configuredStartImmediately) {
            return;
        }
        for (DerivationJob job : getJobs()) {
            if (job instanceof EngineDerivationJob derivationJob && derivationJob.getDerivationEngine() == engine) {
                runNow(job, DerivationRunRequest.PENDING_CHANGES);
            }
        }
    }

    /**
     * Creates a job for every derivation, followed by the jobs added with
     * {@link #addJob(DerivationJob)}. The job of a derivation gets the given
     * schedule, unless the derivation has a schedule of its own in the
     * configuration.
     *
     * @param checkSchedule
     *            schedule for all derivations, or {@code null} for jobs
     *            without schedule
     * @param optimizationSchedule
     *            when the jobs clean up the storage of the derivation data, or
     *            {@code null} to do so only on request
     * @param withOwnSchedules
     *            whether to read the schedules of single derivations from the
     *            configuration
     */
    private List<DerivationJob> createAllJobs(CronExpression checkSchedule, CronExpression optimizationSchedule,
            boolean withOwnSchedules) {
        List<DerivationJob> allJobs = new ArrayList<>();
        for (DerivationEngine<?> engine : DerivationRegistry.getDerivations().getAllEngines()) {
            CronExpression schedule = checkSchedule;
            String ownSchedule = withOwnSchedules ? KitodoConfig.getParameter(getScheduleKey(engine.getName()), "")
                    : "";
            if (StringUtils.isNotBlank(ownSchedule)) {
                schedule = parseSchedule(ownSchedule);
            }
            allJobs.add(new EngineDerivationJob(engine, schedule, optimizationSchedule));
        }
        allJobs.addAll(additionalJobs);
        return allJobs;
    }

    /**
     * Returns the key of the optional entry in kitodo_config.properties with
     * the schedule of a single derivation, which replaces
     * {@code derivation.background.schedule.cron} for it.
     *
     * @param derivationName
     *            name of the derivation, for example "processIndex"
     * @return the key, for example "derivation.processIndex.schedule.cron"
     */
    static String getScheduleKey(String derivationName) {
        return "derivation." + derivationName + ".schedule.cron";
    }

    /**
     * Starts the background thread for the given jobs, with the settings from
     * the configuration.
     */
    private void scheduleJobs(List<DerivationJob> jobsToRun, boolean runAtStartup, boolean scheduled) {
        scheduleJobs(jobsToRun,
            ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVATION_BACKGROUND_BATCH_SIZE),
            ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVATION_BACKGROUND_SLOW_MODE_LOAD),
            ConfigCore.getIntParameterOrDefaultValue(ParameterCore.DERIVATION_META_XML_CHECK_THREADS),
            ConfigCore.getIntParameterOrDefaultValue(
                ParameterCore.DERIVATION_META_XML_CHECK_TIMEOUT_SECONDS),
            runAtStartup, scheduled);
    }

    /**
     * Starts the given jobs: each once now, in the given order, and then on its
     * schedule.
     */
    synchronized void scheduleJobs(List<DerivationJob> jobsToRun, int batchSize, int load, int checkThreads,
            int checkTimeoutSeconds) {
        scheduleJobs(jobsToRun, batchSize, load, checkThreads, checkTimeoutSeconds, true, true);
    }

    /**
     * Starts the background thread for the given jobs. If {@code runAtStartup} is
     * set, each job runs once now, in the given order. If {@code scheduled} is
     * set, each job with a schedule runs on it. Jobs can always be run on request.
     */
    synchronized void scheduleJobs(List<DerivationJob> jobsToRun, int batchSize, int load, int checkThreads,
            int checkTimeoutSeconds, boolean runAtStartup, boolean scheduled) {
        this.configuredBatchSize = batchSize;
        this.configuredSlowModeLoad = load;
        this.configuredCheckThreads = checkThreads;
        this.configuredCheckTimeoutSeconds = checkTimeoutSeconds;
        this.jobs = List.copyOf(jobsToRun);
        ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
        taskScheduler.setPoolSize(1);
        taskScheduler.setThreadNamePrefix("Derivation-");
        taskScheduler.setDaemon(true);
        taskScheduler.setThreadPriority(Thread.MIN_PRIORITY);
        taskScheduler.setWaitForTasksToCompleteOnShutdown(false);
        taskScheduler.setAwaitTerminationSeconds(10);
        // last line of defense; runJob() handles all errors itself
        taskScheduler.setErrorHandler(error -> logger.error("Unexpected error in background job", error));
        taskScheduler.initialize();
        scheduler = taskScheduler;
        nextScheduledRuns.clear();
        anyScheduled = scheduled && jobs.stream().anyMatch(job -> Objects.nonNull(job.getSchedule()));
        if (!runAtStartup) {
            phase = anyScheduled ? DerivationServicePhase.IDLE : DerivationServicePhase.FINISHED;
        } else {
            phase = DerivationServicePhase.RUNNING;
            pendingStartupRuns.set(jobs.size());
            for (DerivationJob job : jobs) {
                taskScheduler.execute(() -> {
                    runJob(job, DerivationRunRequest.SCHEDULED);
                    pendingStartupRuns.decrementAndGet();
                    updateIdlePhase();
                });
            }
        }
        if (!scheduled) {
            return;
        }
        for (DerivationJob job : jobs) {
            if (Objects.nonNull(job.getSchedule())) {
                taskScheduler.schedule(() -> {
                    runJob(job, DerivationRunRequest.SCHEDULED);
                    updateIdlePhase();
                }, createTriggerFor(job));
            }
            if (job instanceof EngineDerivationJob derivationJob
                    && Objects.nonNull(derivationJob.getOutputOptimizationSchedule())) {
                taskScheduler.schedule(() -> {
                    logger.info("Scheduled optimization of {}", job.getName());
                    derivationJob.requestOutputOptimization();
                    runJob(job, DerivationRunRequest.PENDING_CHANGES);
                    updateIdlePhase();
                }, createOutputOptimizationTriggerFor(derivationJob));
            }
        }
    }

    /**
     * Returns a trigger for the schedule on which a job cleans up the storage
     * of the derivation data. As for the checks, the next time is computed when
     * the previous run has ended. It is not shown on the derivation data tab,
     * which shows the next check.
     */
    private static Trigger createOutputOptimizationTriggerFor(EngineDerivationJob job) {
        CronExpression schedule = job.getOutputOptimizationSchedule();
        return triggerContext -> {
            ZonedDateTime next = schedule.next(ZonedDateTime.now());
            if (Objects.nonNull(next)) {
                logger.debug("Next optimization of {} at {}", job.getName(), next.toLocalDateTime().withNano(0));
            }
            return Objects.nonNull(next) ? next.toInstant() : null;
        };
    }

    /**
     * Returns a trigger for the schedule of a job. The next time is computed
     * when the previous run has ended, so a run that takes longer than the
     * interval skips the missed times instead of catching up on them. The next
     * time is also kept for the derivation data tab of the system page.
     */
    private Trigger createTriggerFor(DerivationJob job) {
        CronExpression schedule = job.getSchedule();
        return triggerContext -> {
            ZonedDateTime next = schedule.next(ZonedDateTime.now());
            if (Objects.isNull(next)) {
                nextScheduledRuns.remove(job);
                return null;
            }
            nextScheduledRuns.put(job, next.toInstant());
            if (logger.isDebugEnabled()) {
                long seconds = (Math.max(0, Duration.between(ZonedDateTime.now(), next).toMillis()) + 999) / 1000;
                logger.debug("Next run of {} in {}s, at {}", job.getName(), seconds,
                    next.toLocalDateTime().withNano(0));
            }
            return next.toInstant();
        };
    }

    /**
     * Parses a cron schedule, for the checks or for the optimization. An empty
     * schedule means no regular runs. An invalid schedule is logged, and then
     * there are no regular runs either.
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
            logger.error("Invalid cron expression \"{}\" ({}). The schedule for the derivation data is ignored.",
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
        SearchIndexHealthMonitor.getInstance().stop();
        if (Objects.isNull(scheduler)) {
            return;
        }
        scheduler.shutdown();
        scheduler = null;
        nextScheduledRuns.clear();
        phase = DerivationServicePhase.STOPPED;
        logger.info("Background job for derivation data stopped");
    }

    /**
     * Returns the state of the service.
     *
     * @return the state
     */
    public DerivationServicePhase getPhase() {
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
        return nextScheduledRuns.values().stream().filter(next -> next.isAfter(now)).min(Instant::compareTo).orElse(null);
    }

    /**
     * Returns the name of the job that is running, or ran last.
     *
     * @return the name, or an empty string
     */
    public String getCurrentJobName() {
        DerivationJob job = currentJob;
        return Objects.nonNull(job) ? job.getName() : "";
    }

    /**
     * Returns the step of the job that is running, or ran last.
     *
     * @return the step, or an empty string
     */
    public String getCurrentStep() {
        DerivationJobContext context = currentJobContext;
        return Objects.nonNull(context) ? context.getCurrentStep() : "";
    }

    /**
     * Returns when the current step of the running job started. If this is long
     * ago, the job may hang.
     *
     * @return start of the step, or {@code null} if no job ran yet
     */
    public Instant getStepSince() {
        DerivationJobContext context = currentJobContext;
        return Objects.nonNull(context) ? context.getStepSince() : null;
    }

    /**
     * Returns the number of rows processed in the current step of the job that is
     * running, or in the last step of the job that ran last.
     *
     * @return number of rows
     */
    public long getStepProcessedCount() {
        DerivationJobContext context = currentJobContext;
        return Objects.nonNull(context) ? context.getStepProcessedCount() : 0;
    }

    /**
     * Returns the number of rows checked by the job that is running, or ran last.
     *
     * @return number of rows
     */
    public long getCheckedCount() {
        DerivationJobContext context = currentJobContext;
        return Objects.nonNull(context) ? context.getCheckedCount() : 0;
    }

    /**
     * Returns the outcome of the runs of all jobs, in the order of the jobs.
     *
     * @return the status of each job
     */
    public List<DerivationJobStatus> getJobStatuses() {
        List<DerivationJobStatus> result = new ArrayList<>();
        for (DerivationJob job : jobs) {
            result.add(jobStatuses.getOrDefault(job, new DerivationJobStatus(job.getName(), null, null, null)));
        }
        return result;
    }

    /**
     * Runs one job. Every error ends only this run of the job: it is logged and
     * recorded in the status of the job. A cancelled run is only logged.
     */
    private void runJob(DerivationJob job, DerivationRunRequest request) {
        phase = DerivationServicePhase.RUNNING;
        DerivationJobContext context = new DerivationJobContext(configuredBatchSize, configuredSlowModeLoad,
                configuredCheckThreads, configuredCheckTimeoutSeconds, request);
        // set the context first, so that isRunning(job) never sees the context of the previous job
        currentJobContext = context;
        currentJob = job;
        long start = System.nanoTime();
        DerivationJobStatus previous = jobStatuses.getOrDefault(job,
            new DerivationJobStatus(job.getName(), null, null, null));
        try {
            job.run(context);
            jobStatuses.put(job,
                new DerivationJobStatus(job.getName(), Instant.now(), previous.lastFailure(), previous.lastError()));
            logger.info("{} checked in {}s: {} rows checked, {} rows updated", StringUtils.capitalize(job.getName()),
                TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start), context.getCheckedCount(),
                context.getProcessedCount());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (CancellationException e) {
            logger.info("{} cancelled after {}s: {} rows checked, {} rows updated",
                StringUtils.capitalize(job.getName()), TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start),
                context.getCheckedCount(), context.getProcessedCount());
        } catch (Throwable e) {
            // every error, also an Error, must end only this run, not the background
            // service
            jobStatuses.put(job, new DerivationJobStatus(job.getName(), previous.lastSuccess(), Instant.now(),
                    e.getClass().getSimpleName() + ": " + e.getMessage()));
            logger.error("Background run of {} failed; it runs again on its schedule", job.getName(), e);
        }
    }

    /**
     * Sets the phase after a run: idle if more runs will follow, finished if not.
     * A stopped service stays stopped.
     */
    private void updateIdlePhase() {
        if (phase == DerivationServicePhase.STOPPED) {
            return;
        }
        phase = !anyScheduled && pendingStartupRuns.get() == 0
                ? DerivationServicePhase.FINISHED
                : DerivationServicePhase.IDLE;
    }
}
