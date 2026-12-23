package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.client.UserInternalClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.ScheduleRunDao;
import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleRunPo;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.domain.state.TurnStatus;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.TurnResult;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ScheduleRunStatus;
import com.g2rain.agent.runtime.enums.ScheduleSkipReason;
import com.g2rain.agent.runtime.enums.ScheduleTaskStatus;
import com.g2rain.agent.runtime.enums.ScheduleType;
import com.g2rain.agent.runtime.service.ConversationService;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.basis.enums.BasisErrorCode;
import com.g2rain.basis.vo.UserPrincipalVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.id.IdGenerator;
import com.g2rain.common.model.Result;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ScheduleRunner} 到点执行：跳过、失败、暂停与上下文。
 *
 * @author alpha
 * @since 2026/12/12
 */
class ScheduleRunnerTest {

    private static final long TASK_ID = 42L;

    private static final long RUN_ID = 9001L;

    private static final long ORGAN_ID = 7L;

    private static final long USER_ID = 8L;

    private static final long PASSPORT_ID = 9L;

    private static final long APP_ID = 8801L;


    private ScheduleTaskDao taskDao;

    private ScheduleRunDao runDao;

    private ScheduleTrigger trigger;

    private OwnerContextResolver owners;

    private ConversationService conversationService;

    private ApplicationEventPublisher events;

    private IdGenerator idGenerator;

    private RuntimeProperties properties;

    private ScheduleRunner runner;

    @BeforeEach
    void setUp() {
        taskDao = mock(ScheduleTaskDao.class);
        runDao = mock(ScheduleRunDao.class);
        trigger = mock(ScheduleTrigger.class);
        owners = mock(OwnerContextResolver.class);
        conversationService = mock(ConversationService.class);
        events = mock(ApplicationEventPublisher.class);
        idGenerator = mock(IdGenerator.class);
        properties = new RuntimeProperties();
        when(idGenerator.generateId()).thenReturn(RUN_ID);
        when(runDao.finishRunning(any())).thenReturn(1);
        runner = new ScheduleRunner(taskDao, runDao, trigger, owners, conversationService, events, idGenerator,
            properties);
    }

    @Test
    void misfireBeyondGrace_insertsMissed() {
        ScheduleTaskPo task = task();
        when(taskDao.selectByIdWithoutIsolation(TASK_ID)).thenReturn(task);
        Instant fireAt = Instant.now().minus(properties.getSchedule().getMisfireGrace().plusSeconds(1));

        runner.fire(TASK_ID, fireAt);

        ScheduleRunPo inserted = insertedRun();
        assertEquals(RUN_ID, inserted.getId());
        assertEquals(TASK_ID, inserted.getTaskId());
        assertEquals(ORGAN_ID, inserted.getOrganId());
        assertEquals(ScheduleRunStatus.SKIPPED.name(), inserted.getStatus());
        assertEquals(ScheduleSkipReason.MISSED.name(), inserted.getSkipReason());
        assertNotNull(inserted.getEndedAt());
        verify(owners, never()).resolve(any(), any());
        verify(conversationService, never()).send(any());
        verify(runDao, never()).finishRunning(any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void duplicateInsert_exitsQuietly() {
        doThrow(new DuplicateKeyException("uk_task_fire")).when(runDao).insertWithoutIsolation(any());

        runner.execute(task(), Instant.now());

        verify(owners, never()).resolve(any(), any());
        verify(conversationService, never()).send(any());
        verify(taskDao, never()).markFired(any(), any());
        verify(runDao, never()).finishRunning(any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void overlap_skipsWithoutExecute() {
        when(runDao.selectListWithoutIsolation(any())).thenReturn(List.of(new ScheduleRunPo(), new ScheduleRunPo()));

        runner.execute(task(), Instant.now());

        ScheduleRunPo finished = finishedRun();
        assertEquals(ScheduleRunStatus.SKIPPED.name(), finished.getStatus());
        assertEquals(ScheduleSkipReason.OVERLAP.name(), finished.getSkipReason());
        assertEquals(RUN_ID, finished.getId());
        verify(owners, never()).resolve(any(), any());
        verify(conversationService, never()).send(any());
        verify(taskDao, never()).markFired(any(), any());
        verify(events, never()).publishEvent(any());
    }

    @Test
    void identityNotFound_failsPausesAndSyncs() {
        ScheduleTaskPo latest = task();
        latest.setStatus(ScheduleTaskStatus.PAUSED.name());
        when(taskDao.selectByIdWithoutIsolation(TASK_ID)).thenReturn(latest);
        when(owners.resolve(any(), any()))
            .thenThrow(new BusinessException(BasisErrorCode.USER_NOT_EXISTS_ILLEGAL));

        runner.execute(task(), Instant.now());

        ScheduleRunPo finished = finishedRun();
        assertEquals(ScheduleRunStatus.FAILED.name(), finished.getStatus());
        assertEquals(BasisErrorCode.USER_NOT_EXISTS_ILLEGAL.code(), finished.getErrorCode());
        verify(taskDao).updateStatus(TASK_ID, ScheduleTaskStatus.PAUSED.name(),
            BasisErrorCode.USER_NOT_EXISTS_ILLEGAL.code());
        verify(trigger).sync(latest);
        ScheduleRunFinished event = published();
        assertEquals(ScheduleRunStatus.FAILED, event.status());
        assertEquals(BasisErrorCode.USER_NOT_EXISTS_ILLEGAL.code(), event.errorCode());
        verify(runDao, never()).selectLatestSettled(any(), anyInt());
    }

    @Test
    void basisUnavailable_failsWithoutPause() {
        when(owners.resolve(any(), any())).thenThrow(new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE));
        ScheduleRunPo settled = new ScheduleRunPo();
        settled.setStatus(ScheduleRunStatus.DONE.name());
        int max = properties.getSchedule().getMaxConsecutiveFailures();
        when(runDao.selectLatestSettled(TASK_ID, max)).thenReturn(List.of(settled));

        runner.execute(task(), Instant.now());

        ScheduleRunPo finished = finishedRun();
        assertEquals(ScheduleRunStatus.FAILED.name(), finished.getStatus());
        assertEquals(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE.code(), finished.getErrorCode());
        verify(taskDao).markFired(eq(TASK_ID), any());
        verify(taskDao, never()).updateStatus(any(), any(), nullable(String.class));
        verify(trigger, never()).sync(any());
    }

    @Test
    void consecutiveFailures_pausesWhenMaxReached() {
        when(owners.resolve(any(), any())).thenReturn(PrincipalContext.of());
        when(conversationService.send(any())).thenReturn(TurnResult.fail("conv-1", "失败"));
        int max = properties.getSchedule().getMaxConsecutiveFailures();
        when(runDao.selectLatestSettled(TASK_ID, max)).thenReturn(failedRuns(max));
        ScheduleTaskPo latest = task();
        latest.setStatus(ScheduleTaskStatus.PAUSED.name());
        when(taskDao.selectByIdWithoutIsolation(TASK_ID)).thenReturn(latest);

        runner.execute(task(), Instant.now());

        assertEquals(ScheduleRunStatus.FAILED.name(), finishedRun().getStatus());
        verify(taskDao).updateStatus(TASK_ID, ScheduleTaskStatus.PAUSED.name(),
            RuntimeErrorCode.SCHEDULE_FAILURES_EXCEEDED.code());
        verify(trigger).sync(latest);
    }

    @Test
    void once_marksEndedWhenExecutionStarts() {
        ScheduleTaskPo task = task();
        task.setScheduleType(ScheduleType.ONCE.name());
        when(taskDao.selectByIdWithoutIsolation(TASK_ID)).thenReturn(task);
        when(owners.resolve(any(), any())).thenReturn(PrincipalContext.of());
        when(conversationService.send(any())).thenReturn(TurnResult.done("conv-1", null, "ok"));

        runner.fire(TASK_ID, Instant.now());

        InOrder order = inOrder(taskDao);
        order.verify(taskDao).updateStatus(eq(TASK_ID), eq(ScheduleTaskStatus.ENDED.name()), isNull());
        order.verify(taskDao).markFired(eq(TASK_ID), any());
        verify(taskDao, never()).updateStatus(eq(TASK_ID), eq(ScheduleTaskStatus.PAUSED.name()), nullable(String.class));
    }

    @Test
    void once_missed_marksEndedAndSkipped() {
        ScheduleTaskPo task = task();
        task.setScheduleType(ScheduleType.ONCE.name());
        when(taskDao.selectByIdWithoutIsolation(TASK_ID)).thenReturn(task);
        Instant fireAt = Instant.now().minus(properties.getSchedule().getMisfireGrace().plusSeconds(1));

        runner.fire(TASK_ID, fireAt);

        ScheduleRunPo inserted = insertedRun();
        assertEquals(ScheduleRunStatus.SKIPPED.name(), inserted.getStatus());
        assertEquals(ScheduleSkipReason.MISSED.name(), inserted.getSkipReason());
        verify(taskDao).updateStatus(eq(TASK_ID), eq(ScheduleTaskStatus.ENDED.name()), isNull());
        verify(taskDao, never()).markFired(any(), any());
        verify(conversationService, never()).send(any());
    }

    @Test
    void once_executeDirectly_doesNotEnd() {
        ScheduleTaskPo task = task();
        task.setScheduleType(ScheduleType.ONCE.name());
        when(owners.resolve(any(), any())).thenReturn(PrincipalContext.of());
        when(conversationService.send(any())).thenReturn(TurnResult.done("conv-1", null, "ok"));

        runner.execute(task, Instant.now());

        verify(taskDao).markFired(eq(TASK_ID), any());
        verify(taskDao, never()).updateStatus(eq(TASK_ID), eq(ScheduleTaskStatus.ENDED.name()), isNull());
    }

    @Test
    void cron_fire_doesNotEnd() {
        ScheduleTaskPo task = task();
        when(taskDao.selectByIdWithoutIsolation(TASK_ID)).thenReturn(task);
        when(owners.resolve(any(), any())).thenReturn(PrincipalContext.of());
        when(conversationService.send(any())).thenReturn(TurnResult.done("conv-1", null, "ok"));

        runner.fire(TASK_ID, Instant.now());

        verify(taskDao).markFired(eq(TASK_ID), any());
        verify(taskDao, never()).updateStatus(eq(TASK_ID), eq(ScheduleTaskStatus.ENDED.name()), isNull());
    }

    @ParameterizedTest
    @MethodSource("turnStatuses")
    void turnStatus_mapsToRunStatus(TurnStatus turnStatus, ScheduleRunStatus expected) {
        TurnResult result = new TurnResult();
        result.setStatus(turnStatus);
        result.setConversationId("conv-1");
        result.setContent("body");
        when(owners.resolve(any(), any())).thenReturn(PrincipalContext.of());
        when(conversationService.send(any())).thenReturn(result);

        runner.execute(task(), Instant.now());

        ScheduleRunPo finished = finishedRun();
        assertEquals(expected.name(), finished.getStatus());
        assertEquals("conv-1", finished.getConversationId());
        verify(taskDao, never()).updateStatus(any(), any(), nullable(String.class));
    }

    @Test
    void finishRunningZero_doesNotPublish() {
        when(owners.resolve(any(), any())).thenReturn(PrincipalContext.of());
        when(conversationService.send(any())).thenReturn(TurnResult.done("conv-1", null, "ok"));
        when(runDao.finishRunning(any())).thenReturn(0);

        runner.execute(task(), Instant.now());

        verify(events, never()).publishEvent(any());
        verify(runDao, never()).selectLatestSettled(any(), anyInt());
    }

    @Test
    void sendUsesOwnerContextAndBasisUsesBackend() {
        UserInternalClient users = mock(UserInternalClient.class);
        UserPrincipalVo vo = new UserPrincipalVo();
        vo.setPassportId(PASSPORT_ID);
        vo.setApplicationId(APP_ID);
        vo.setUserId(USER_ID);
        vo.setOrganId(ORGAN_ID);
        when(users.principal(eq(ORGAN_ID), eq(USER_ID), eq(APP_ID))).thenAnswer(invocation -> {
            PrincipalContext current = PrincipalContextHolder.require();
            assertNull(current.getApplicationId());
            assertTrue(current.isBackEnd());
            return Result.success(vo);
        });
        runner = new ScheduleRunner(taskDao, runDao, trigger, new OwnerContextResolver(users), conversationService,
            events, idGenerator, properties);
        ScheduleTaskPo task = task();
        when(conversationService.send(any())).thenAnswer(invocation -> {
            PrincipalContext current = PrincipalContextHolder.require();
            assertEquals(APP_ID, current.getApplicationId());
            assertEquals(Boolean.TRUE, current.getAttribute(RuntimeUtils.UNATTENDED));
            TurnRequest request = invocation.getArgument(0);
            assertEquals("schedule", request.getChannel());
            assertEquals(task.getAgentId(), request.getAgentId());
            assertEquals(task.getPrompt(), request.getUserInput());
            return TurnResult.done("conv-1", null, "ok");
        });

        runner.execute(task, Instant.now());

        verify(users).principal(ORGAN_ID, USER_ID, APP_ID);
        verify(conversationService).send(any());
    }

    private static Stream<Arguments> turnStatuses() {
        return Stream.of(
            Arguments.of(TurnStatus.DONE, ScheduleRunStatus.DONE),
            Arguments.of(TurnStatus.CANCELLED, ScheduleRunStatus.DONE),
            Arguments.of(TurnStatus.WAITING, ScheduleRunStatus.WAITING),
            Arguments.of(TurnStatus.FAILED, ScheduleRunStatus.FAILED)
        );
    }

    private ScheduleRunPo insertedRun() {
        ArgumentCaptor<ScheduleRunPo> captor = ArgumentCaptor.forClass(ScheduleRunPo.class);
        verify(runDao).insertWithoutIsolation(captor.capture());
        return captor.getValue();
    }

    private ScheduleRunPo finishedRun() {
        ArgumentCaptor<ScheduleRunPo> captor = ArgumentCaptor.forClass(ScheduleRunPo.class);
        verify(runDao).finishRunning(captor.capture());
        return captor.getValue();
    }

    private ScheduleRunFinished published() {
        ArgumentCaptor<ScheduleRunFinished> captor = ArgumentCaptor.forClass(ScheduleRunFinished.class);
        verify(events).publishEvent(captor.capture());
        return captor.getValue();
    }

    private static List<ScheduleRunPo> failedRuns(int count) {
        List<ScheduleRunPo> runs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ScheduleRunPo row = new ScheduleRunPo();
            row.setStatus(ScheduleRunStatus.FAILED.name());
            runs.add(row);
        }
        return runs;
    }

    private static ScheduleTaskPo task() {
        ScheduleTaskPo task = new ScheduleTaskPo();
        task.setId(TASK_ID);
        task.setOrganId(ORGAN_ID);
        task.setUserId(USER_ID);
        task.setPassportId(PASSPORT_ID);
        task.setApplicationId(APP_ID);
        task.setAcceptLanguage("zh-CN");
        task.setTimeZone("Asia/Shanghai");
        task.setAgentId(100L);
        task.setTaskName("日报");
        task.setScheduleType(ScheduleType.CRON.name());
        task.setCronExpr("0 0 9 * * *");
        task.setStatus(ScheduleTaskStatus.ACTIVE.name());
        task.setPrompt("汇总昨天");
        return task;
    }
}
