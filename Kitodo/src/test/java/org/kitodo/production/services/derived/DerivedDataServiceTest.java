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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
            service.start(List.of(job("first", null, context -> runs.add("first")),
                job("second", null, context -> runs.add("second"))), 500, 100, 1, 60);
            waitFor(() -> service.getPhase() == DerivedDataService.Phase.FINISHED);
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
            service.start(List.of(job("failing", everySecond, context -> {
                failingRuns.incrementAndGet();
                throw new OutOfMemoryError("simulated");
            }), job("healthy", everySecond, context -> healthyRuns.incrementAndGet())), 500, 100, 1, 60);
            waitFor(() -> failingRuns.get() >= 3 && healthyRuns.get() >= 3);
            DerivedDataService.JobStatus failing = service.getJobStatuses().get(0);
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
        service.start(List.of(job("slow", null, context -> {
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
        waitFor(interrupted::get);
        assertEquals(DerivedDataService.Phase.STOPPED, service.getPhase());
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            assertTrue(System.currentTimeMillis() < deadline, "Condition not reached in time");
            Thread.sleep(50);
        }
    }

    private static DerivedDataJob job(String name, CronExpression schedule, JobBody body) {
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
                body.run(context);
            }
        };
    }

    @FunctionalInterface
    private interface JobBody {
        void run(DerivedDataJobContext context) throws InterruptedException;
    }
}
