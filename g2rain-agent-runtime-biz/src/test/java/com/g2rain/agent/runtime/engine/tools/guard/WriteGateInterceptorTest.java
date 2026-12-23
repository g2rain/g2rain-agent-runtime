package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.Outcome;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.engine.state.PrewriteResult;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.nullable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link WriteGateInterceptor} 写确认闸与预写登记验收。
 *
 * @author alpha
 * @since 2026/12/10
 */
class WriteGateInterceptorTest {

    private final RuntimeStateFacade stateFacade = mock(RuntimeStateFacade.class);

    private final WriteGateInterceptor interceptor = new WriteGateInterceptor(stateFacade, new RuntimeProperties(),
        new TokenMeter(new RuntimeProperties()));

    @Test
    void builtin_shouldPass() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolInvokeRequest request = request(new HashMap<>(), false, writeSpec());
        when(request.toolCallback()).thenReturn(new BuiltinToolCallback(delegate, BuiltinToolCategory.CONTROL,
            BuiltinToolAction.FINISH, RuntimeMessage.STEP_FINISH));

        assertTrue(interceptor.before(request).isEmpty());
    }

    @Test
    void nonWrite_shouldPass() {
        ToolSpec spec = new ToolSpec();
        spec.setSideEffect(SideEffect.NONE);
        ToolInvokeRequest request = request(new HashMap<>(), false, spec);

        assertTrue(interceptor.before(request).isEmpty());
    }

    @Test
    void writeUnapproved_shouldDeferAndNoteGatedWrite() {
        Map<String, Object> notes = new HashMap<>();
        when(stateFacade.existing(any(), any())).thenReturn(Optional.empty());
        ToolInvokeRequest request = request(notes, false, writeSpec());

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(Outcome.DEFERRED, observation.outcome());
        assertEquals(RuntimeErrorCode.APPROVAL_REQUIRED, observation.errorCode());
        assertEquals(ModelHint.WRITE_NEED_APPROVAL.text(), observation.text());
        assertEquals(ModelHint.NEXT_APPROVAL.text(), observation.next());
        PendingAction pending = (PendingAction) notes.get(NodeNote.GATED_WRITE.wire());
        assertEquals("call-1", pending.callId());
        assertEquals("save", pending.toolName());
    }

    @Test
    void sameToolRetry_shouldUpdateCallId() {
        Map<String, Object> notes = new HashMap<>();
        notes.put(NodeNote.GATED_WRITE.wire(),
            new PendingAction("call-0", "save", JsonNodeFactory.instance.objectNode()));
        when(stateFacade.existing(any(), any())).thenReturn(Optional.empty());
        ToolInvokeRequest request = request(notes, false, writeSpec());
        when(request.callId()).thenReturn("call-2");

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(Outcome.DEFERRED, observation.outcome());
        PendingAction pending = (PendingAction) notes.get(NodeNote.GATED_WRITE.wire());
        assertEquals("call-2", pending.callId());
        assertEquals("save", pending.toolName());
    }

    @Test
    void pendingOtherTool_shouldRejectGatedWrite() {
        Map<String, Object> notes = new HashMap<>();
        notes.put(NodeNote.GATED_WRITE.wire(),
            new PendingAction("call-del", "delete", JsonNodeFactory.instance.objectNode()));
        when(stateFacade.existing(any(), any())).thenReturn(Optional.empty());
        ToolInvokeRequest request = request(notes, false, writeSpec());

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(Outcome.REJECTED, observation.outcome());
        assertEquals(RuntimeErrorCode.GATED_WRITE_PENDING, observation.errorCode());
        assertEquals(ModelHint.WRITE_GATED_PENDING.text("tool", "delete"), observation.text());
        assertEquals(ModelHint.NEXT_APPROVAL.text(), observation.next());
    }

    @Test
    void unattended_shouldPrewriteAndPass() {
        when(stateFacade.existing(any(), any())).thenReturn(Optional.empty());
        when(stateFacade.prewrite(any(), any())).thenReturn(new PrewriteResult.Proceed("ev-u"));
        Map<String, Object> notes = new HashMap<>();
        ToolInvokeRequest request = request(notes, false, writeSpec());
        PrincipalContext context = PrincipalContext.of();
        context.putAttribute(RuntimeUtils.UNATTENDED, true);
        AtomicReference<Optional<Observation>> held = new AtomicReference<>();

        PrincipalContextHolder.runWith(context, () -> held.set(interceptor.before(request)));

        assertTrue(held.get().isEmpty());
        assertTrue(notes.isEmpty());
        verify(stateFacade).prewrite(any(), any());
        verify(request).evidenceId("ev-u");
    }

    @Test
    void approved_shouldPrewriteAndPass() {
        when(stateFacade.existing(any(), any())).thenReturn(Optional.empty());
        when(stateFacade.prewrite(any(), any())).thenReturn(new PrewriteResult.Proceed("ev-1"));
        ToolInvokeRequest request = request(new HashMap<>(), true, writeSpec());

        assertTrue(interceptor.before(request).isEmpty());
        verify(request).evidenceId("ev-1");
    }

    @Test
    void reused_shouldReturnSuccess() {
        EvidenceHead head = EvidenceHead.fromRecord("ev-9", "save", SideEffect.WRITE, EvidenceStatus.SUCCESS, true,
            false, FailureKind.NONE, null, null, "已保存", null, List.of(), null, 1, "trace", null);
        ObjectNode payload = JsonNodeFactory.instance.objectNode().put("ok", true);
        when(stateFacade.existing(any(), any())).thenReturn(Optional.of(new PrewriteResult.Reused("ev-9")));
        when(stateFacade.payload(any(), eq("task-1"), eq("ev-9"))).thenReturn(payload);
        ToolInvokeRequest request = request(new HashMap<>(), false, writeSpec());
        when(request.context().scope().evidence()).thenReturn(List.of(head));

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(Outcome.SUCCESS, observation.outcome());
        assertEquals("{\"ok\":true}", observation.text());
        assertEquals(payload, observation.data());
    }

    @Test
    void blockedUnknown_shouldDeferPendingVerify() {
        when(stateFacade.existing(any(), any()))
            .thenReturn(Optional.of(new PrewriteResult.Blocked("ev-x", EvidenceStatus.UNKNOWN)));
        ToolInvokeRequest request = request(new HashMap<>(), false, writeSpec());

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(Outcome.DEFERRED, observation.outcome());
        assertEquals(RuntimeErrorCode.WRITE_PENDING_VERIFY, observation.errorCode());
        assertEquals(RuntimeErrorCode.WRITE_PENDING_VERIFY.getMessage(), observation.text());
        assertEquals(ModelHint.NEXT_WAIT_WRITE.text(), observation.next());
    }

    @Test
    void approvedFailed_shouldReplaceNext() {
        ToolInvokeRequest request = request(new HashMap<>(), true, writeSpec());
        Observation failed = Observation.failed(RuntimeErrorCode.TOOL_BUSINESS_FAILED, "保存失败", "修正后再调用");

        Observation observation = interceptor.after(request, failed);
        assertEquals(Outcome.FAILED, observation.outcome());
        assertEquals("保存失败", observation.text());
        assertEquals(RuntimeErrorCode.TOOL_BUSINESS_FAILED, observation.errorCode());
        assertEquals(ModelHint.NEXT_APPROVED_FAILED.text(), observation.next());
    }

    private static ToolSpec writeSpec() {
        ToolSpec spec = new ToolSpec();
        spec.setSideEffect(SideEffect.WRITE);
        return spec;
    }

    private static ToolInvokeRequest request(Map<String, Object> notes, boolean approved, ToolSpec spec) {
        NodeScope scope = mock(NodeScope.class);
        doReturn(notes).when(scope).state();
        doAnswer(invocation -> notes.get(((NodeNote<?>) invocation.getArgument(0)).wire()))
            .when(scope).note(any(NodeNote.class));
        doAnswer(invocation -> {
            NodeNote<?> key = invocation.getArgument(0);
            Object value = invocation.getArgument(1);
            if (Objects.isNull(value)) {
                notes.remove(key.wire());
            } else {
                notes.put(key.wire(), value);
            }
            return null;
        }).when(scope).note(any(NodeNote.class), nullable(Object.class));
        when(scope.evidence()).thenReturn(List.of());

        TurnScope turn = mock(TurnScope.class);
        GraphFrame frame = mock(GraphFrame.class);
        when(frame.turn()).thenReturn(turn);
        ToolExecutionContext context = mock(ToolExecutionContext.class);
        when(context.scope()).thenReturn(scope);
        when(context.approvedWrite()).thenReturn(approved);
        when(context.getFrame()).thenReturn(frame);
        when(context.getTaskId()).thenReturn("task-1");

        ToolInvokeRequest request = mock(ToolInvokeRequest.class);
        when(request.toolCallback()).thenReturn(mock(ToolCallback.class));
        when(request.context()).thenReturn(context);
        when(request.contract()).thenReturn(spec);
        when(request.writes()).thenReturn(spec.writes());
        when(request.toolName()).thenReturn("save");
        when(request.callId()).thenReturn("call-1");
        when(request.args()).thenReturn(JsonNodeFactory.instance.objectNode().put("id", 1));
        when(request.notices()).thenReturn(List.of());
        return request;
    }
}
