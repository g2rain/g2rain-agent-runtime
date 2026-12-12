package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ScheduleTaskStatus;
import com.g2rain.agent.runtime.enums.ScheduleType;
import com.g2rain.common.exception.BusinessException;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.exceptions.TaskInstanceCurrentlyExecutingException;
import com.github.kagkarlsson.scheduler.exceptions.TaskInstanceNotFoundException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * {@link ScheduleTrigger} 的下次执行时间、周期间隔与调度实例同步。
 *
 * @author alpha
 * @since 2026/12/12
 */
class ScheduleTriggerTest {

    private static final long TASK_ID = 42L;

    private static final Duration MIN_INTERVAL = Duration.ofHours(1);

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final SchedulerClient schedulerClient = mock(SchedulerClient.class);

    private final ScheduleTaskDao taskDao = mock(ScheduleTaskDao.class);

    private final ScheduleTrigger trigger = new ScheduleTrigger(schedulerClient, taskDao);

    @Test
    void cronNextFire_usesTaskTimeZone() {
        Instant after = Instant.parse("2026-06-01T00:00:00Z");
        Instant shanghai = ScheduleTrigger.nextFire(cronTask("Asia/Shanghai"), after);
        Instant newYork = ScheduleTrigger.nextFire(cronTask("America/New_York"), after);

        assertEquals(Instant.parse("2026-06-01T01:00:00Z"), shanghai);
        assertEquals(Instant.parse("2026-06-01T13:00:00Z"), newYork);
        assertTrue(shanghai.isAfter(after));
        assertTrue(newYork.isAfter(after));
    }

    @Test
    void oncePast_returnsNull() {
        ScheduleTaskPo task = new ScheduleTaskPo();
        task.setScheduleType(ScheduleType.ONCE.name());
        task.setRunAt(LocalDateTime.now().minusHours(1));

        assertNull(ScheduleTrigger.nextFire(task, Instant.now()));
    }

    @Test
    void dailyCron_passesMinInterval() {
        assertDoesNotThrow(() -> ScheduleTrigger.requireInterval("0 0 9 * * *", SHANGHAI, MIN_INTERVAL));
    }

    @Test
    void everyFiveMinutes_rejected() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> ScheduleTrigger.requireInterval("0 */5 * * * *", SHANGHAI, MIN_INTERVAL));

        assertEquals(RuntimeErrorCode.SCHEDULE_INTERVAL_TOO_SHORT.code(), ex.getErrorCode());
    }

    @Test
    void nineAndNineThirty_rejected() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> ScheduleTrigger.requireInterval("0 0,30 9 * * *", SHANGHAI, MIN_INTERVAL));

        assertEquals(RuntimeErrorCode.SCHEDULE_INTERVAL_TOO_SHORT.code(), ex.getErrorCode());
    }

    @Test
    void sync_currentlyExecuting_doesNotRethrow() {
        AtomicBoolean hit = new AtomicBoolean();
        doAnswer(invocation -> {
            hit.set(true);
            throw new TaskInstanceCurrentlyExecutingException("g2rain-schedule-fire", String.valueOf(TASK_ID));
        }).when(schedulerClient).schedule(any(), any(), any());

        assertDoesNotThrow(() -> trigger.sync(cronTask("Asia/Shanghai")));
        assertTrue(hit.get());
        verify(taskDao, never()).updateNextFire(any(), any());
        verify(schedulerClient, never()).cancel(any());
    }

    @Test
    void sync_notFound_doesNotRethrow() {
        AtomicBoolean hit = new AtomicBoolean();
        doAnswer(invocation -> {
            hit.set(true);
            throw new TaskInstanceNotFoundException("g2rain-schedule-fire", String.valueOf(TASK_ID));
        }).when(schedulerClient).cancel(any());
        ScheduleTaskPo task = cronTask("Asia/Shanghai");
        task.setStatus(ScheduleTaskStatus.PAUSED.name());

        assertDoesNotThrow(() -> trigger.sync(task));
        assertTrue(hit.get());
        verify(taskDao).updateNextFire(eq(TASK_ID), isNull());
        verify(schedulerClient, never()).schedule(any(), any(), any());
    }

    private static ScheduleTaskPo cronTask(String timeZone) {
        ScheduleTaskPo task = new ScheduleTaskPo();
        task.setId(TASK_ID);
        task.setScheduleType(ScheduleType.CRON.name());
        task.setCronExpr("0 0 9 * * *");
        task.setTimeZone(timeZone);
        task.setStatus(ScheduleTaskStatus.ACTIVE.name());
        return task;
    }
}
