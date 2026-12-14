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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.support.CronExpression;

public class DerivedDataServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 10, 15, 30);

    @Test
    public void shouldCheckEveryHourByDefault() {
        CronExpression schedule = DerivedDataService.parseSchedule("0 0 * * * *");
        assertEquals(Duration.ofMinutes(44).plusSeconds(30), DerivedDataService.timeToNextCheck(schedule, NOW));
    }

    @Test
    public void shouldCheckAtNight() {
        CronExpression schedule = DerivedDataService.parseSchedule(" 0 30 2 * * * ");
        assertEquals(Duration.ofHours(16).plusMinutes(14).plusSeconds(30),
            DerivedDataService.timeToNextCheck(schedule, NOW));
    }

    @Test
    public void shouldAcceptMacros() {
        CronExpression schedule = DerivedDataService.parseSchedule("@daily");
        assertNotNull(schedule);
        assertEquals(Duration.ofHours(13).plusMinutes(44).plusSeconds(30),
            DerivedDataService.timeToNextCheck(schedule, NOW));
    }

    @Test
    public void shouldCheckOnlyOnceIfScheduleIsEmpty() {
        assertNull(DerivedDataService.parseSchedule(""));
        assertNull(DerivedDataService.parseSchedule(null));
    }

    @Test
    public void shouldCheckOnlyOnceIfScheduleIsInvalid() {
        // classic Unix cron with five fields is not accepted
        assertNull(DerivedDataService.parseSchedule("0 * * * *"));
        assertNull(DerivedDataService.parseSchedule("every hour"));
    }

    @Test
    public void shouldRunAllJobsAtStartupInOrder() throws InterruptedException {
        List<String> runs = new CopyOnWriteArrayList<>();
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(createJob("first", null, () -> runs.add("first")),
                createJob("second", null, () -> runs.add("second"))), 500, 100, 1, 60);
            waitUntil(() -> service.getPhase() == DerivedDataServicePhase.FINISHED);
            assertEquals(List.of("first", "second"), runs);
            assertNotNull(service.getJobStatuses().get(1).lastSuccess());
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldKeepRunningJobsAfterErrors() throws InterruptedException {
        AtomicInteger failingRuns = new AtomicInteger();
        AtomicInteger healthyRuns = new AtomicInteger();
        CronExpression everySecond = CronExpression.parse("* * * * * *");
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(createJob("failing", everySecond, () -> {
                failingRuns.incrementAndGet();
                throw new OutOfMemoryError("simulated");
            }), createJob("healthy", everySecond, () -> healthyRuns.incrementAndGet())), 500, 100, 1, 60);
            waitUntil(() -> failingRuns.get() >= 3 && healthyRuns.get() >= 3);
            DerivedDataJobStatus failing = service.getJobStatuses().get(0);
            assertEquals("OutOfMemoryError: simulated", failing.lastError());
            assertNotNull(failing.lastFailure());
            assertNotNull(service.getJobStatuses().get(1).lastSuccess());
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldInterruptRunningJobWhenStopped() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        DerivedDataService service = new DerivedDataService();
        service.scheduleJobs(List.of(createJob("slow", null, () -> {
            started.countDown();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            }
        })), 500, 100, 1, 60);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        service.stop();
        waitUntil(interrupted::get);
        assertEquals(DerivedDataServicePhase.STOPPED, service.getPhase());
    }

    @Test
    public void shouldRunJobsOnlyOnScheduleIfNotRunAtStartup() throws InterruptedException {
        AtomicInteger yearlyRuns = new AtomicInteger();
        AtomicInteger secondlyRuns = new AtomicInteger();
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(createJob("yearly", CronExpression.parse("0 0 0 1 1 *"),
                () -> yearlyRuns.incrementAndGet()), createJob("secondly", CronExpression.parse("* * * * * *"),
                    () -> secondlyRuns.incrementAndGet())), 500, 100, 1, 60, false, true);
            assertEquals(DerivedDataServicePhase.IDLE, service.getPhase());
            waitUntil(() -> secondlyRuns.get() >= 1);
            assertEquals(0, yearlyRuns.get(), "a job must not run at startup, only on its schedule");
            // the run that was just counted may still be finishing
            waitUntil(() -> service.getPhase() == DerivedDataServicePhase.IDLE);
            // the secondly job is due next, the yearly one much later
            Instant nextRun = service.getNextScheduledRun();
            assertNotNull(nextRun);
            assertTrue(nextRun.isBefore(Instant.now().plusSeconds(2)), "next run at " + nextRun);
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldReportTheNextScheduledRun() {
        CronExpression yearly = CronExpression.parse("0 0 0 1 1 *");
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(createJob("yearly", yearly, () -> { })), 500, 100, 1, 60, false, true);
            assertEquals(yearly.next(ZonedDateTime.now()).toInstant(), service.getNextScheduledRun());
        } finally {
            service.stop();
        }
        assertNull(service.getNextScheduledRun());
    }

    @Test
    public void shouldRunJobsOnlyOnRequestIfNotStartedForStartup() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();
        DerivedDataJob counting = createJob("counting", null, () -> runs.incrementAndGet());
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(counting), 500, 100, 1, 60, false, false);
            assertEquals(DerivedDataServicePhase.FINISHED, service.getPhase(),
                "Without a startup run and a schedule, the service only waits for requests");
            Thread.sleep(200);
            assertEquals(0, runs.get());

            assertTrue(service.runNow(counting));
            waitUntil(() -> runs.get() == 1 && service.getPhase() != DerivedDataServicePhase.RUNNING);
            assertNotNull(service.getJobStatuses().get(0).lastSuccess());
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldQueueRequestedJobOnlyOnce() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch blockingStarted = new CountDownLatch(1);
        AtomicInteger requestedRuns = new AtomicInteger();
        DerivedDataJob blocking = createJob("blocking", null, () -> {
            blockingStarted.countDown();
            release.await();
        });
        DerivedDataJob requested = createJob("requested", null, () -> requestedRuns.incrementAndGet());
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(blocking, requested), 500, 100, 1, 60, false, false);
            assertTrue(service.runNow(blocking));
            assertTrue(blockingStarted.await(5, TimeUnit.SECONDS));
            assertTrue(service.isRunning(blocking));

            assertTrue(service.runNow(requested));
            assertTrue(service.isQueued(requested));
            assertFalse(service.runNow(requested), "A waiting job must not be queued twice");

            release.countDown();
            waitUntil(() -> requestedRuns.get() == 1 && !service.isQueued(requested));
            Thread.sleep(200);
            assertEquals(1, requestedRuns.get());
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldNotRunJobsAfterStop() {
        DerivedDataJob job = createJob("any", null, () -> {
        });
        DerivedDataService service = new DerivedDataService();
        service.scheduleJobs(List.of(job), 500, 100, 1, 60, false, false);
        service.stop();
        assertFalse(service.runNow(job));
    }

    @Test
    public void shouldCancelRunningJobDuringItsPause() throws InterruptedException {
        AtomicReference<DerivedDataJobContext> context = new AtomicReference<>();
        CountDownLatch pausing = new CountDownLatch(1);
        DerivedDataJob endless = createContextCapturingJob("endless", context, () -> {
            while (true) {
                pausing.countDown();
                // one second of work at a load of 1 % means a pause of 99 seconds
                context.get().pauseForLoadLimit(System.nanoTime() - TimeUnit.SECONDS.toNanos(1));
            }
        });
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(endless), 500, 1, 1, 60, false, false);
            assertTrue(service.runNow(endless));
            assertTrue(pausing.await(5, TimeUnit.SECONDS));

            assertTrue(service.cancelJob(endless));

            waitUntil(() -> !service.isRunning(endless));
            DerivedDataJobStatus status = service.getJobStatuses().get(0);
            assertNull(status.lastFailure(), "A cancelled run is not a failure");
            assertNull(status.lastSuccess());
            assertFalse(service.cancelJob(endless), "Nothing is left to cancel");
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldNotRunCancelledWaitingJob() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch blockingStarted = new CountDownLatch(1);
        AtomicInteger waitingRuns = new AtomicInteger();
        DerivedDataJob blocking = createJob("blocking", null, () -> {
            blockingStarted.countDown();
            release.await();
        });
        DerivedDataJob waiting = createJob("waiting", null, () -> waitingRuns.incrementAndGet());
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(blocking, waiting), 500, 100, 1, 60, false, false);
            assertTrue(service.runNow(blocking));
            assertTrue(blockingStarted.await(5, TimeUnit.SECONDS));
            assertTrue(service.runNow(waiting));

            assertTrue(service.cancelJob(waiting));
            assertFalse(service.isQueued(waiting));
            release.countDown();

            waitUntil(() -> !service.isRunning(blocking));
            Thread.sleep(200);
            assertEquals(0, waitingRuns.get());
            // it can be requested again
            assertTrue(service.runNow(waiting));
            waitUntil(() -> waitingRuns.get() == 1);
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldSwitchRunningJobToFast() throws InterruptedException {
        AtomicReference<DerivedDataJobContext> context = new AtomicReference<>();
        AtomicInteger steps = new AtomicInteger();
        DerivedDataJob endless = createContextCapturingJob("endless", context, () -> {
            while (true) {
                steps.incrementAndGet();
                context.get().pauseForLoadLimit(System.nanoTime() - TimeUnit.SECONDS.toNanos(1));
            }
        });
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(endless), 500, 1, 1, 60, false, false);
            assertTrue(service.runNow(endless));
            waitUntil(() -> steps.get() == 1);
            Thread.sleep(200);
            assertEquals(1, steps.get(), "The slow job must still be pausing");
            assertEquals(DerivationSpeed.SLOW, service.getCurrentRunSpeed());

            assertTrue(service.setJobSpeed(endless, DerivationSpeed.FAST));

            waitUntil(() -> steps.get() > 100);
            assertEquals(DerivationSpeed.FAST, service.getCurrentRunSpeed());
            service.cancelJob(endless);
            waitUntil(() -> !service.isRunning(endless));
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldCombineRequestsForWaitingJob() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch blockingStarted = new CountDownLatch(1);
        DerivedDataJob blocking = createJob("blocking", null, () -> {
            blockingStarted.countDown();
            release.await();
        });
        AtomicReference<DerivedDataJobContext> context = new AtomicReference<>();
        DerivedDataJob requested = createContextCapturingJob("requested", context, () -> { });
        DerivedDataService service = new DerivedDataService();
        try {
            service.scheduleJobs(List.of(blocking, requested), 500, 100, 1, 60, false, false);
            assertTrue(service.runNow(blocking));
            assertTrue(blockingStarted.await(5, TimeUnit.SECONDS));

            assertTrue(service.runNow(requested, DerivedDataRunRequest.PENDING_CHANGES));
            assertFalse(service.runNow(requested,
                new DerivedDataRunRequest(DerivationSpeed.FAST, DerivationScope.FULL_CHECK)));
            assertFalse(service.runNow(requested, DerivedDataRunRequest.PENDING_CHANGES));
            release.countDown();

            waitUntil(() -> Objects.nonNull(context.get()) && !service.isRunning(requested));
            assertEquals(DerivationSpeed.FAST, context.get().getSpeed());
            assertEquals(DerivationScope.FULL_CHECK, context.get().getScope());
        } finally {
            service.stop();
        }
    }

    @Test
    public void shouldMergeRunRequests() {
        DerivedDataRunRequest fastPending = new DerivedDataRunRequest(DerivationSpeed.FAST, DerivationScope.PENDING);
        assertEquals(new DerivedDataRunRequest(DerivationSpeed.FAST, DerivationScope.FULL_CHECK),
            fastPending.mergeWith(DerivedDataRunRequest.SCHEDULED));
        assertEquals(DerivedDataRunRequest.PENDING_CHANGES,
            DerivedDataRunRequest.PENDING_CHANGES.mergeWith(DerivedDataRunRequest.PENDING_CHANGES));
    }

    /**
     * Waits until the condition is met, failing the test after ten seconds.
     */
    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            assertTrue(System.currentTimeMillis() < deadline, "Condition not reached in time");
            Thread.sleep(50);
        }
    }

    /**
     * Creates a test job that runs the given test code, ignoring its context.
     */
    private static DerivedDataJob createJob(String name, CronExpression schedule, TestJobBody body) {
        return new DerivedDataJob() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public CronExpression getSchedule() {
                return schedule;
            }

            @Override
            public void run(DerivedDataJobContext context) throws InterruptedException {
                body.run();
            }
        };
    }

    /**
     * Creates a job without schedule that stores its context for the test and
     * then runs the given test code.
     */
    private static DerivedDataJob createContextCapturingJob(String name, AtomicReference<DerivedDataJobContext> context,
            TestJobBody body) {
        return new DerivedDataJob() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public CronExpression getSchedule() {
                return null;
            }

            @Override
            public void run(DerivedDataJobContext runContext) throws InterruptedException {
                context.set(runContext);
                body.run();
            }
        };
    }
}
