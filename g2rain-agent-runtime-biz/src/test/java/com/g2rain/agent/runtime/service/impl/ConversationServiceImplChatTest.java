package com.g2rain.agent.runtime.service.impl;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dto.ChatConversationSelectDto;
import com.g2rain.agent.runtime.engine.TurnPipeline;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.event.EventPublisher;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.service.ChatConversationService;
import com.g2rain.agent.runtime.service.ChatMessageService;
import com.g2rain.agent.runtime.service.ChatProgressService;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.vo.ChatConversationVo;
import com.g2rain.agent.runtime.vo.ChatMessageVo;
import com.g2rain.agent.runtime.vo.ChatProgressVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import com.g2rain.data.redis.DistributedLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConversationServiceImplChatTest {

    private ConversationServiceImpl service;
    private ChatConversationService chatConversationService;
    private ChatMessageService chatMessageService;
    private ChatProgressService chatProgressService;
    private DistributedLock distributedLock;
    private RuntimeStateFacade runtimeStateFacade;
    private TurnMediaSupport mediaSupport;

    @BeforeEach
    void setUp() {
        chatConversationService = mock(ChatConversationService.class);
        chatMessageService = mock(ChatMessageService.class);
        chatProgressService = mock(ChatProgressService.class);
        distributedLock = mock(DistributedLock.class);
        runtimeStateFacade = mock(RuntimeStateFacade.class);
        mediaSupport = mock(TurnMediaSupport.class);
        service = new ConversationServiceImpl(distributedLock, runtimeStateFacade,
            mock(TurnPipeline.class), mock(EventPublisher.class), mock(StepEvents.class),
            chatConversationService, chatMessageService, chatProgressService, new RuntimeProperties(),
            mediaSupport);
    }

    @Test
    void listConversations_shouldForceCurrentOwner() {
        runAs(77L, () -> service.listConversations(null, null, null));

        verify(chatConversationService).selectSummaryByCursor(eq(10001L), eq(List.of(77L)), isNull(), isNull(), eq(20));
    }

    @Test
    void listConversations_includesVisitorAndEmployeeOwners() {
        runAs(77L, 88L, () -> service.listConversations(null, null, null));

        verify(chatConversationService).selectSummaryByCursor(eq(10001L), eq(List.of(77L, 88L)), isNull(), isNull(), eq(20));
    }

    @Test
    void listConversations_capsSizeAndPassesCursor() {
        runAs(77L, () -> service.listConversations("2026-01-07 12:00:00", 9L, 500));

        verify(chatConversationService).selectSummaryByCursor(eq(10001L), eq(List.of(77L)),
            eq(java.time.LocalDateTime.of(2026, 1, 7, 12, 0, 0)), eq(9L), eq(100));
    }

    @Test
    void listMessages_ofOthersConversation_shouldBeForbidden() {
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of());

        runAs(77L, () -> {
            BusinessException ex = assertThrows(BusinessException.class,
                () -> service.listMessages("c-other", null, null, null));
            assertEquals(RuntimeErrorCode.CONVERSATION_FORBIDDEN.code(), ex.getErrorCode());
        });
        verify(chatMessageService, never()).selectByCursor(any(), any(), any(), any(), anyInt());
    }

    @Test
    void send_withTooLongInput_shouldBeRejectedBeforeLocking() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setUserInput("字".repeat(new RuntimeProperties().getState().getUserInputMaxChars() + 1));

        runAs(77L, () -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.send(request));
            assertEquals(SystemErrorCode.PARAM_EXCEEDS_SIZE.code(), ex.getErrorCode());
        });
        verify(chatConversationService, never()).selectSummaryList(any());
    }

    @Test
    void send_withUnknownConversationId_shouldBeForbiddenWithoutCreating() {
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of());
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setConversationId("c-unknown");

        runAs(77L, () -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.send(request));
            assertEquals(RuntimeErrorCode.CONVERSATION_FORBIDDEN.code(), ex.getErrorCode());
        });
        verify(chatConversationService, never()).save(any());
    }

    @Test
    void send_withVisitorOwnedConversationPassesOwnerCheck() {
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of(new ChatConversationVo()));
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setConversationId("c-visitor");

        runAs(77L, 88L, () -> service.send(request));

        ArgumentCaptor<ChatConversationSelectDto> captor = ArgumentCaptor.forClass(ChatConversationSelectDto.class);
        verify(chatConversationService).selectSummaryList(captor.capture());
        assertEquals(List.of(77L, 88L), captor.getValue().getUserIds());
    }

    @Test
    void listMessages_ofOwnConversation_shouldQueryByConversation() {
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of(new ChatConversationVo()));

        runAs(77L, 88L, () -> service.listMessages("c-own", null, null, null));

        ArgumentCaptor<ChatConversationSelectDto> ownerCaptor = ArgumentCaptor.forClass(ChatConversationSelectDto.class);
        verify(chatConversationService).selectSummaryList(ownerCaptor.capture());
        assertEquals(List.of(77L, 88L), ownerCaptor.getValue().getUserIds());

        verify(chatMessageService).selectByCursor(eq(10001L), eq("c-own"), isNull(), isNull(), eq(30));
    }

    @Test
    void listMessages_capsSizeAndPassesCursorInOrder() {
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of(new ChatConversationVo()));
        ChatMessageVo older = message("USER", "USER_TEXT", null, "t-1");
        older.setId(1L);
        older.setCreatedAtMs(100L);
        ChatMessageVo newer = message("AGENT", "AGENT_REPLY", null, "t-1");
        newer.setId(2L);
        newer.setCreatedAtMs(100L);
        when(chatMessageService.selectByCursor(any(), any(), any(), any(), anyInt()))
            .thenReturn(List.of(older, newer));

        AtomicReference<List<ChatMessageVo>> page = new AtomicReference<>();
        runAs(77L, () -> page.set(service.listMessages("c-own", 100L, 3L, 200)));

        verify(chatMessageService).selectByCursor(eq(10001L), eq("c-own"), eq(100L), eq(3L), eq(100));
        // 批内正序：同时间按 id 升序由 Mapper 保证，服务原样返回
        assertEquals(List.of(older, newer), page.get());
        assertEquals(1L, page.get().getFirst().getId());
        assertEquals(2L, page.get().get(1).getId());
    }

    @Test
    void listMessages_shouldAttachProgressToFinalReplyWithoutExtra() {
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of(new ChatConversationVo()));
        ChatMessageVo user = message("USER", "USER_TEXT", null, "t-1");
        ChatMessageVo reply = message("AGENT", "AGENT_REPLY", null, "t-1");
        ChatMessageVo inner = message("AGENT", "AGENT_REPLY", "n-1", "t-1");
        when(chatMessageService.selectByCursor(any(), any(), any(), any(), anyInt()))
            .thenReturn(List.of(user, reply, inner));
        ChatProgressVo step = new ChatProgressVo();
        step.setTraceId("t-1");
        step.setStepId("s-1");
        step.setExtra("{\"model\":\"secret\"}");
        when(chatProgressService.selectList(any())).thenReturn(List.of(step));

        runAs(77L, () -> service.listMessages("c-own", null, null, null));

        assertEquals(List.of(step), reply.getProgress());
        assertNull(step.getExtra());
        assertNull(user.getProgress());
        assertNull(inner.getProgress());
    }

    @Test
    void listAttachments_ofOthersConversation_shouldBeForbidden() {
        ChatMessageVo message = message("AGENT", "AGENT_REPLY", null, "t-1");
        message.setMessageId("m-1");
        message.setConversationId("c-other");
        when(chatMessageService.selectList(any())).thenReturn(List.of(message));
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of());

        runAs(77L, () -> {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.listAttachments("m-1"));
            assertEquals(RuntimeErrorCode.CONVERSATION_FORBIDDEN.code(), ex.getErrorCode());
        });
        verify(mediaSupport, never()).hydrateGenerationFields(any(), any(), any());
    }

    @Test
    void listAttachments_ofOwn_shouldHydrateAndReturn() {
        ChatMessageVo message = message("AGENT", "AGENT_REPLY", null, "t-1");
        message.setMessageId("m-1");
        message.setConversationId("c-own");
        message.setAttachments(List.of(new Attachment(AttachmentType.VIDEO, "", "", null, 55L, null)));
        when(chatMessageService.selectList(any())).thenReturn(List.of(message));
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of(new ChatConversationVo()));

        AtomicReference<List<Attachment>> held = new AtomicReference<>();
        runAs(77L, () -> held.set(service.listAttachments("m-1")));

        verify(mediaSupport).hydrateGenerationFields(any(), any(), any());
        assertEquals(1, held.get().size());
        assertEquals(55L, held.get().getFirst().generationId());
    }

    @Test
    void withoutUser_shouldBeUnauthenticatedOnEnsureOwned() {
        runAs(null, () -> {
            BusinessException ex = assertThrows(BusinessException.class,
                () -> service.ensureConversationOwned("c-1"));
            assertEquals(SystemErrorCode.UNAUTHENTICATED.code(), ex.getErrorCode());
        });
    }

    private static ChatMessageVo message(String role, String type, String nodeId, String traceId) {
        ChatMessageVo vo = new ChatMessageVo();
        vo.setRole(role);
        vo.setMessageType(type);
        vo.setNodeId(nodeId);
        vo.setTraceId(traceId);
        return vo;
    }

    @Test
    void deleteConversation_ofOthers_shouldBeForbidden() {
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of());

        runAs(77L, () -> assertThrows(BusinessException.class, () -> service.deleteConversation("c-other")));
        verify(chatConversationService, never()).delete(anyLong());
    }

    @Test
    void deleteConversation_ofOwn_shouldDelete() {
        ChatConversationVo own = new ChatConversationVo();
        own.setId(9L);
        when(chatConversationService.selectSummaryList(any())).thenReturn(List.of(own));
        when(distributedLock.waitLockWithWatchdog(anyString(), anyBoolean(), any()))
            .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(2).get());

        runAs(77L, 88L, () -> service.deleteConversation("c-own"));

        ArgumentCaptor<ChatConversationSelectDto> ownerCaptor = ArgumentCaptor.forClass(ChatConversationSelectDto.class);
        verify(chatConversationService).selectSummaryList(ownerCaptor.capture());
        assertEquals(List.of(77L, 88L), ownerCaptor.getValue().getUserIds());
        verify(chatConversationService).delete(9L);
        verify(runtimeStateFacade).discard("10001", "c-own");
    }

    @Test
    void withoutUser_shouldBeUnauthenticated() {
        runAs(null, () -> {
            BusinessException ex = assertThrows(BusinessException.class,
                () -> service.listConversations(null, null, null));
            assertEquals(SystemErrorCode.UNAUTHENTICATED.code(), ex.getErrorCode());
        });
    }

    private static void runAs(Long userId, Runnable action) {
        runAs(userId, null, action);
    }

    private static void runAs(Long userId, Long visitorId, Runnable action) {
        PrincipalContext context = PrincipalContext.of();
        context.setApplicationId(1001L);
        context.setOrganId(10001L);
        context.setUserId(userId);
        context.setVisitorId(visitorId);
        PrincipalContextHolder.runWith(context, action);
    }
}
