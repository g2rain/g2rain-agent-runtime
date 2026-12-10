package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.Outcome;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext.FingerprintDecision;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link FingerprintInterceptor} 连续相同指纹预警与熔断验收。
 *
 * @author alpha
 * @since 2026/12/10
 */
class FingerprintInterceptorTest {

    private static final String FP = "save|same";

    private final FingerprintInterceptor interceptor = new FingerprintInterceptor(new RuntimeProperties());

    @Test
    void controlBuiltin_shouldPassWithoutRecording() {
        assertExempt(BuiltinToolCategory.CONTROL, BuiltinToolAction.FINISH, RuntimeMessage.STEP_FINISH);
    }

    @Test
    void nodeBuiltin_shouldPassWithoutRecording() {
        assertExempt(BuiltinToolCategory.NODE, BuiltinToolAction.OUTPUT, RuntimeMessage.STEP_OUTPUT);
    }

    @Test
    void tripWhileRunning_shouldRejectAndFail() {
        ToolExecutionContext context = context();
        context.recordFingerprint(FP);
        context.recordFingerprint(FP);
        ToolInvokeRequest request = request(context, mock(ToolCallback.class));
        String message = ModelHint.FINGERPRINT_TRIP.text("tool", "save");

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(Outcome.REJECTED, observation.outcome());
        assertEquals(RuntimeErrorCode.FINGERPRINT_TRIP, observation.errorCode());
        assertEquals(message, observation.text());
        assertEquals(ModelHint.NEXT_STOPPED.text(), observation.next());
        assertEquals(NodeStatus.FAILED, context.getNodeStatus());
        assertEquals(message, context.getFailReason());
    }

    @Test
    void tripWhileNotRunning_shouldThrowNodeNotRunning() {
        ToolExecutionContext context = context();
        context.applyFinish("done");
        context.recordFingerprint(FP);
        context.recordFingerprint(FP);
        ToolInvokeRequest request = request(context, mock(ToolCallback.class));

        BusinessException ex = assertThrows(BusinessException.class, () -> interceptor.before(request));
        assertEquals(RuntimeErrorCode.NODE_NOT_RUNNING.code(), ex.getErrorCode());
        assertEquals("DONE", ex.getIndexArgs()[0]);
        assertEquals(NodeStatus.DONE, context.getNodeStatus());
    }

    @Test
    void warn_shouldPassWithoutRecording() {
        ToolExecutionContext context = context();
        context.recordFingerprint(FP);
        ToolInvokeRequest request = request(context, mock(ToolCallback.class));
        assertEquals(FingerprintDecision.WARN, context.peekFingerprintDecision(FP, 3));

        assertTrue(interceptor.before(request).isEmpty());
        assertEquals(FingerprintDecision.WARN, context.peekFingerprintDecision(FP, 3));
        assertEquals(NodeStatus.RUNNING, context.getNodeStatus());
    }

    @Test
    void success_shouldRecordFingerprint() {
        ToolExecutionContext context = context();
        ToolInvokeRequest request = request(context, mock(ToolCallback.class));
        Observation success = Observation.success("ok", null);
        assertEquals(FingerprintDecision.OK, context.peekFingerprintDecision(FP, 3));

        assertSame(success, interceptor.after(request, success));
        assertEquals(FingerprintDecision.WARN, context.peekFingerprintDecision(FP, 3));
    }

    private void assertExempt(BuiltinToolCategory category, BuiltinToolAction action, RuntimeMessage step) {
        ToolExecutionContext context = context();
        ToolCallback callback = new BuiltinToolCallback(mock(ToolCallback.class), category, action, step);
        ToolInvokeRequest request = request(context, callback);
        Observation success = Observation.success("ok", null);

        assertTrue(interceptor.before(request).isEmpty());
        assertSame(success, interceptor.after(request, success));
        assertEquals(FingerprintDecision.OK, context.peekFingerprintDecision(FP, 3));
    }

    private static ToolInvokeRequest request(ToolExecutionContext context, ToolCallback callback) {
        ToolInvokeRequest request = mock(ToolInvokeRequest.class);
        when(request.context()).thenReturn(context);
        when(request.toolCallback()).thenReturn(callback);
        when(request.toolName()).thenReturn("save");
        when(request.fingerprint()).thenReturn(FP);
        return request;
    }

    private static ToolExecutionContext context() {
        GraphFrame frame = mock(GraphFrame.class);
        when(frame.skills()).thenReturn(List.of());
        when(frame.findSkill(nullable(String.class))).thenReturn(null);
        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        return new ToolExecutionContext(frame, node, mock(NodeScope.class));
    }
}
