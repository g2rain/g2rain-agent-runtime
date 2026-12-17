package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.client.UserInternalClient;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.basis.enums.BasisErrorCode;
import com.g2rain.basis.vo.UserPrincipalVo;
import com.g2rain.common.enums.OrganType;
import com.g2rain.common.enums.SessionType;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.model.Result;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link OwnerContextResolver} 把 Basis 身份收成创建者上下文。
 *
 * @author alpha
 * @since 2026/12/12
 */
class OwnerContextResolverTest {

    private static final long ORGAN_ID = 7L;

    private static final long USER_ID = 8L;

    private static final long PASSPORT_ID = 9L;

    private static final long APP_ID = 8801L;

    private static final String TRACE_ID = "trace-1";

    private final UserInternalClient users = mock(UserInternalClient.class);

    private final OwnerContextResolver resolver = new OwnerContextResolver(users);

    @Test
    void mapsPrincipalFields() {
        UserPrincipalVo vo = principal();
        AtomicReference<PrincipalContext> backend = new AtomicReference<>();
        when(users.principal(eq(ORGAN_ID), eq(USER_ID), eq(APP_ID))).thenAnswer(invocation -> {
            PrincipalContext current = PrincipalContextHolder.require();
            assertNull(current.getApplicationId());
            assertTrue(current.isBackEnd());
            assertEquals(TRACE_ID, current.getTraceId());
            assertEquals("ja", current.getAcceptLanguage());
            backend.set(current);
            return Result.success(vo);
        });

        PrincipalContext owner = resolver.resolve(task(PASSPORT_ID), TRACE_ID);

        assertEquals(vo.getClientId(), owner.getClientId());
        assertEquals(vo.getSessionType(), owner.getSessionType());
        assertEquals(vo.getPassportId(), owner.getPassportId());
        assertEquals(vo.getUserId(), owner.getUserId());
        assertEquals(vo.getMemberId(), owner.getMemberId());
        assertEquals(vo.getVisitorId(), owner.getVisitorId());
        assertEquals(vo.getName(), owner.getName());
        assertTrue(owner.isAdminUser());
        assertEquals(vo.getOrganId(), owner.getOrganId());
        assertEquals(vo.getOrganName(), owner.getOrganName());
        assertEquals(vo.getOrganType(), owner.getOrganType());
        assertFalse(owner.isAdminCompany());
        assertEquals(vo.getDeptPath(), owner.getDeptPath());
        assertEquals(vo.getApplicationId(), owner.getApplicationId());
        assertEquals(vo.getApplicationOrganId(), owner.getApplicationOrganId());
        assertEquals(TRACE_ID, owner.getTraceId());
        assertEquals("ja", owner.getAcceptLanguage());
        assertNotNull(backend.get());
        assertEquals(backend.get().getRequestId(), owner.getRequestId());
        assertEquals(backend.get().getRequestTime(), owner.getRequestTime());
        assertNotNull(owner.getRequestId());
        assertNotNull(owner.getRequestTime());
        assertFalse(owner.isBackEnd());
        verify(users).principal(ORGAN_ID, USER_ID, APP_ID);
    }

    @Test
    void passportMismatch_rejectsAsUserNotExists() {
        UserPrincipalVo vo = principal();
        vo.setPassportId(PASSPORT_ID + 1);
        when(users.principal(eq(ORGAN_ID), eq(USER_ID), eq(APP_ID))).thenReturn(Result.success(vo));

        BusinessException ex = assertThrows(BusinessException.class, () -> resolver.resolve(task(PASSPORT_ID), TRACE_ID));

        assertEquals(BasisErrorCode.USER_NOT_EXISTS_ILLEGAL.code(), ex.getErrorCode());
        assertEquals(BasisErrorCode.USER_NOT_EXISTS_ILLEGAL.kind(), ex.getErrorKind());
    }

    @Test
    void resolveByOrganUser_setsIdentityAndTrace() {
        PrincipalContext owner = resolver.resolve(ORGAN_ID, USER_ID, TRACE_ID);

        assertEquals(ORGAN_ID, owner.getOrganId());
        assertEquals(USER_ID, owner.getUserId());
        assertEquals(TRACE_ID, owner.getTraceId());
        assertNotNull(owner.getRequestId());
        assertNotNull(owner.getRequestTime());
    }

    private static UserPrincipalVo principal() {
        UserPrincipalVo vo = new UserPrincipalVo();
        vo.setClientId("client-1");
        vo.setSessionType(SessionType.USER);
        vo.setPassportId(PASSPORT_ID);
        vo.setUserId(USER_ID);
        vo.setMemberId(11L);
        vo.setVisitorId(12L);
        vo.setName("张三");
        vo.setAdminUser(true);
        vo.setOrganId(ORGAN_ID);
        vo.setOrganName("示例公司");
        vo.setOrganType(OrganType.COMPANY);
        vo.setAdminCompany(false);
        vo.setDeptPath("/1/2");
        vo.setApplicationId(8801L);
        vo.setApplicationOrganId(8802L);
        return vo;
    }

    private static ScheduleTaskPo task(long passportId) {
        ScheduleTaskPo task = new ScheduleTaskPo();
        task.setOrganId(ORGAN_ID);
        task.setUserId(USER_ID);
        task.setPassportId(passportId);
        task.setApplicationId(APP_ID);
        task.setAcceptLanguage("ja");
        return task;
    }
}
