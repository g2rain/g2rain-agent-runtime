package com.g2rain.agent.runtime.service.impl;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.ScheduleRunDao;
import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleRunPo;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleRunSelectDto;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ScheduleRunServiceImpl} 手写接口：归属与未读上限。
 *
 * @author alpha
 * @since 2026/12/12
 */
class ScheduleRunServiceImplTest {

    private static final long USER_ID = 77L;
    private static final long TASK_ID = 1001L;
    private static final long RUN_ID = 2001L;

    private ScheduleRunDao runDao;
    private ScheduleTaskDao taskDao;
    private ScheduleRunServiceImpl service;

    @BeforeEach
    void setUp() {
        runDao = mock(ScheduleRunDao.class);
        taskDao = mock(ScheduleTaskDao.class);
        service = new ScheduleRunServiceImpl();
        ReflectionTestUtils.setField(service, "scheduleRunDao", runDao);
        ReflectionTestUtils.setField(service, "scheduleTaskDao", taskDao);
        ReflectionTestUtils.setField(service, "runtimeProperties", new RuntimeProperties());
    }

    @Test
    void mine_otherUsersTask_isDataNotExists() {
        ScheduleTaskPo other = new ScheduleTaskPo();
        other.setId(TASK_ID);
        other.setUserId(88L);
        when(taskDao.selectById(TASK_ID)).thenReturn(other);

        PageSelectListDto<ScheduleRunSelectDto> page = new PageSelectListDto<>();
        ScheduleRunSelectDto query = new ScheduleRunSelectDto();
        query.setTaskId(TASK_ID);
        page.setQuery(query);

        runAsUser(() -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.mine(page));
            assertEquals(SystemErrorCode.DATA_NOT_EXISTS.code(), ex.getErrorCode());
        });
        verify(runDao, never()).selectByTask(any());
    }

    @Test
    void unread_respectsUnreadMax() {
        ScheduleTaskPo mine = new ScheduleTaskPo();
        mine.setId(TASK_ID);
        mine.setUserId(USER_ID);
        when(taskDao.selectList(any())).thenReturn(List.of(mine));
        when(runDao.selectUnread(eq(List.of(TASK_ID)), eq(100))).thenReturn(List.of());

        runAsUser(() -> service.unread());
        verify(runDao).selectUnread(eq(List.of(TASK_ID)), eq(100));
    }

    @Test
    void read_requiresOwnedTask() {
        ScheduleRunPo run = new ScheduleRunPo();
        run.setId(RUN_ID);
        run.setTaskId(TASK_ID);
        when(runDao.selectById(RUN_ID)).thenReturn(run);
        when(taskDao.selectById(TASK_ID)).thenReturn(null);

        runAsUser(() -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.read(RUN_ID));
            assertEquals(SystemErrorCode.DATA_NOT_EXISTS.code(), ex.getErrorCode());
        });
        verify(runDao, never()).update(any());
    }

    @Test
    void read_marksOwnedRun() {
        ScheduleRunPo run = new ScheduleRunPo();
        run.setId(RUN_ID);
        run.setTaskId(TASK_ID);
        ScheduleTaskPo task = new ScheduleTaskPo();
        task.setId(TASK_ID);
        task.setUserId(USER_ID);
        when(runDao.selectById(RUN_ID)).thenReturn(run);
        when(taskDao.selectById(TASK_ID)).thenReturn(task);
        when(runDao.update(any())).thenReturn(1);

        runAsUser(() -> assertEquals(1, service.read(RUN_ID)));
        verify(runDao).update(any());
        verify(runDao, never()).selectUnread(any(), anyInt());
    }

    private static void runAsUser(Runnable action) {
        PrincipalContext context = PrincipalContext.of();
        context.setUserId(USER_ID);
        context.setOrganId(10001L);
        PrincipalContextHolder.runWith(context, action);
    }
}
