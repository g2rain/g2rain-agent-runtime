package com.g2rain.agent.runtime.service.impl;

import com.g2rain.agent.runtime.client.AgentProfiles;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleTaskFormDto;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ScheduleTaskStatus;
import com.g2rain.agent.runtime.enums.ScheduleType;
import com.g2rain.agent.runtime.schedule.ScheduleRunner;
import com.g2rain.agent.runtime.schedule.ScheduleTrigger;
import com.g2rain.agent.studio.vo.AgentCatalogItemVo;
import com.g2rain.common.enums.SessionType;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.id.IdGenerator;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ScheduleTaskServiceImpl} 手写管理接口：归属、上限、表单与调度同步。
 *
 * @author alpha
 * @since 2026/12/12
 */
class ScheduleTaskServiceImplTest {

    private static final long USER_ID = 77L;
    private static final long OTHER_USER = 88L;
    private static final long TASK_ID = 1001L;
    private static final long AGENT_ID = 9L;
    private static final long APP_ID = 200L;

    private ScheduleTaskDao taskDao;
    private ScheduleTrigger trigger;
    private ScheduleRunner runner;
    private AgentProfiles agentProfiles;
    private ScheduleTaskServiceImpl service;

    @BeforeEach
    void setUp() {
        taskDao = mock(ScheduleTaskDao.class);
        trigger = mock(ScheduleTrigger.class);
        runner = mock(ScheduleRunner.class);
        agentProfiles = mock(AgentProfiles.class);
        service = new ScheduleTaskServiceImpl();
        ReflectionTestUtils.setField(service, "scheduleTaskDao", taskDao);
        ReflectionTestUtils.setField(service, "scheduleTrigger", trigger);
        ReflectionTestUtils.setField(service, "scheduleRunner", runner);
        ReflectionTestUtils.setField(service, "agentProfiles", agentProfiles);
        ReflectionTestUtils.setField(service, "runtimeProperties", new RuntimeProperties());
        IdGenerator idGenerator = mock(IdGenerator.class);
        when(idGenerator.generateId()).thenReturn(TASK_ID);
        service.setIdGenerator(idGenerator);
    }

    @Test
    void requireOwned_missingOrOtherUser_isDataNotExists() {
        when(taskDao.selectById(TASK_ID)).thenReturn(null);
        runAsUser(() -> {
            BusinessException missing = assertThrows(BusinessException.class, () -> service.pause(TASK_ID));
            assertEquals(SystemErrorCode.DATA_NOT_EXISTS.code(), missing.getErrorCode());
        });

        ScheduleTaskPo other = ownedTask();
        other.setUserId(OTHER_USER);
        when(taskDao.selectById(TASK_ID)).thenReturn(other);
        runAsUser(() -> {
            BusinessException forbidden = assertThrows(BusinessException.class, () -> service.pause(TASK_ID));
            assertEquals(SystemErrorCode.DATA_NOT_EXISTS.code(), forbidden.getErrorCode());
        });
        verify(trigger, never()).sync(any());
    }

    @Test
    void create_visitorRejected() {
        when(agentProfiles.resolveProfile(AGENT_ID)).thenReturn(new AgentCatalogItemVo());
        runAs(SessionType.ANONYMOUS, () -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.create(cronForm()));
            assertEquals(RuntimeErrorCode.SCHEDULE_SESSION_UNSUPPORTED.code(), ex.getErrorCode());
        });
        verify(taskDao, never()).insert(any());
    }

    @Test
    void create_limitExceeded() {
        ScheduleTaskPo active = ownedTask();
        when(taskDao.selectList(any())).thenReturn(java.util.Collections.nCopies(20, active));
        runAsUser(() -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.create(cronForm()));
            assertEquals(RuntimeErrorCode.SCHEDULE_LIMIT_EXCEEDED.code(), ex.getErrorCode());
        });
    }

    @Test
    void create_invalidCronAndShortInterval() {
        when(taskDao.selectList(any())).thenReturn(List.of());
        when(agentProfiles.resolveProfile(AGENT_ID)).thenReturn(new AgentCatalogItemVo());
        ScheduleTaskFormDto badCron = cronForm();
        badCron.setCronExpr("not-a-cron");
        runAsUser(() -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.create(badCron));
            assertEquals(SystemErrorCode.PARAM_VAL_INVALID.code(), ex.getErrorCode());
        });

        ScheduleTaskFormDto shortInterval = cronForm();
        shortInterval.setCronExpr("0 */5 * * * *");
        runAsUser(() -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.create(shortInterval));
            assertEquals(RuntimeErrorCode.SCHEDULE_INTERVAL_TOO_SHORT.code(), ex.getErrorCode());
        });
    }

    @Test
    void create_oncePastRejected() {
        when(taskDao.selectList(any())).thenReturn(List.of());
        when(agentProfiles.resolveProfile(AGENT_ID)).thenReturn(new AgentCatalogItemVo());
        ScheduleTaskFormDto form = onceForm(LocalDateTime.now().minusHours(1));
        runAsUser(() -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.create(form));
            assertEquals(SystemErrorCode.PARAM_VAL_INVALID.code(), ex.getErrorCode());
        });
    }

    @Test
    void create_clearsMutualExclusiveFields() {
        when(taskDao.selectList(any())).thenReturn(List.of());
        when(agentProfiles.resolveProfile(AGENT_ID)).thenReturn(new AgentCatalogItemVo());
        when(taskDao.insert(any())).thenReturn(1);

        ScheduleTaskFormDto cron = cronForm();
        cron.setRunAt(LocalDateTime.now().plusDays(1));
        runAsUser(() -> service.create(cron));
        org.mockito.ArgumentCaptor<ScheduleTaskPo> cronCaptor =
            org.mockito.ArgumentCaptor.forClass(ScheduleTaskPo.class);
        verify(taskDao).insert(cronCaptor.capture());
        assertNull(cronCaptor.getValue().getRunAt());
        assertEquals("0 0 9 * * *", cronCaptor.getValue().getCronExpr());
        verify(trigger).sync(any());

        org.mockito.Mockito.reset(taskDao, trigger);
        when(taskDao.selectList(any())).thenReturn(List.of());
        when(taskDao.insert(any())).thenReturn(1);
        ScheduleTaskFormDto once = onceForm(LocalDateTime.now().plusDays(1));
        once.setCronExpr("0 0 9 * * *");
        runAsUser(() -> service.create(once));
        org.mockito.ArgumentCaptor<ScheduleTaskPo> onceCaptor =
            org.mockito.ArgumentCaptor.forClass(ScheduleTaskPo.class);
        verify(taskDao).insert(onceCaptor.capture());
        assertNull(onceCaptor.getValue().getCronExpr());
        verify(trigger).sync(any());
    }

    @Test
    void pauseResumeDelete_callSync() {
        ScheduleTaskPo active = ownedTask();
        when(taskDao.selectById(TASK_ID)).thenReturn(active);
        when(taskDao.updateStatus(eq(TASK_ID), eq(ScheduleTaskStatus.PAUSED.name()), isNull())).thenReturn(1);
        when(taskDao.delete(TASK_ID)).thenReturn(1);

        runAsUser(() -> assertEquals(1, service.pause(TASK_ID)));
        verify(trigger).sync(any());

        org.mockito.Mockito.reset(trigger);
        active.setStatus(ScheduleTaskStatus.PAUSED.name());
        when(taskDao.updateStatus(eq(TASK_ID), eq(ScheduleTaskStatus.ACTIVE.name()), isNull())).thenReturn(1);
        runAsUser(() -> assertEquals(1, service.resume(TASK_ID)));
        verify(trigger).sync(any());

        org.mockito.Mockito.reset(trigger);
        org.mockito.ArgumentCaptor<ScheduleTaskPo> deleted =
            org.mockito.ArgumentCaptor.forClass(ScheduleTaskPo.class);
        runAsUser(() -> assertEquals(1, service.delete(TASK_ID)));
        verify(trigger).sync(deleted.capture());
        assertEquals(ScheduleTaskStatus.ENDED.name(), deleted.getValue().getStatus());
    }

    @Test
    void resume_endedOncePast_rejected() {
        ScheduleTaskPo ended = ownedTask();
        ended.setStatus(ScheduleTaskStatus.ENDED.name());
        ended.setScheduleType(ScheduleType.ONCE.name());
        ended.setRunAt(LocalDateTime.now().minusHours(1));
        when(taskDao.selectById(TASK_ID)).thenReturn(ended);

        runAsUser(() -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.resume(TASK_ID));
            assertEquals(SystemErrorCode.PARAM_VAL_INVALID.code(), ex.getErrorCode());
        });
        verify(trigger, never()).sync(any());
    }

    @Test
    void runNow_acceptsOwnedTask() {
        when(taskDao.selectById(TASK_ID)).thenReturn(ownedTask());
        runAsUser(() -> assertEquals(1, service.runNow(TASK_ID)));
        verify(runner).runNow(any());
    }

    private static ScheduleTaskFormDto cronForm() {
        ScheduleTaskFormDto form = new ScheduleTaskFormDto();
        form.setAgentId(AGENT_ID);
        form.setTaskName("日报");
        form.setPrompt("汇总昨天");
        form.setScheduleType(ScheduleType.CRON);
        form.setCronExpr("0 0 9 * * *");
        form.setTimeZone("Asia/Shanghai");
        return form;
    }

    private static ScheduleTaskFormDto onceForm(LocalDateTime runAt) {
        ScheduleTaskFormDto form = new ScheduleTaskFormDto();
        form.setAgentId(AGENT_ID);
        form.setTaskName("提醒");
        form.setPrompt("提醒我");
        form.setScheduleType(ScheduleType.ONCE);
        form.setRunAt(runAt);
        form.setTimeZone("Asia/Shanghai");
        return form;
    }

    private static ScheduleTaskPo ownedTask() {
        ScheduleTaskPo task = new ScheduleTaskPo();
        task.setId(TASK_ID);
        task.setUserId(USER_ID);
        task.setOrganId(10001L);
        task.setPassportId(501L);
        task.setApplicationId(APP_ID);
        task.setStatus(ScheduleTaskStatus.ACTIVE.name());
        task.setScheduleType(ScheduleType.CRON.name());
        task.setCronExpr("0 0 9 * * *");
        task.setTimeZone("Asia/Shanghai");
        return task;
    }

    private static void runAsUser(Runnable action) {
        runAs(SessionType.USER, action);
    }

    private static void runAs(SessionType sessionType, Runnable action) {
        PrincipalContext context = PrincipalContext.of();
        context.setSessionType(sessionType);
        context.setOrganId(10001L);
        context.setUserId(USER_ID);
        context.setPassportId(501L);
        context.setApplicationId(APP_ID);
        context.setAcceptLanguage("zh-CN");
        PrincipalContextHolder.runWith(context, action);
    }
}
