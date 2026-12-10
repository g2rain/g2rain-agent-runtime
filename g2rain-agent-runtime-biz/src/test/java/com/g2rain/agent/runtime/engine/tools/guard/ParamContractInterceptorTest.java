package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.Platform;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.ArgSpec;
import com.g2rain.agent.runtime.spec.MissingActionType;
import com.g2rain.agent.runtime.spec.MissingSpec;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import org.junit.jupiter.api.Test;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ParamContractInterceptor} 参数契约校验与溯源拒调验收。
 *
 * @author alpha
 * @since 2026/12/10
 */
class ParamContractInterceptorTest {

    private final SourceResolver sourceResolver = mock(SourceResolver.class);

    private final ParamContractInterceptor interceptor = new ParamContractInterceptor(sourceResolver);

    @Test
    void builtin_shouldPass() {
        ToolCallback delegate = mock(ToolCallback.class);
        BuiltinToolCallback callback = new BuiltinToolCallback(delegate, BuiltinToolCategory.CONTROL,
            BuiltinToolAction.FINISH, RuntimeMessage.STEP_FINISH);
        ToolInvokeRequest request = request(callback, plainContext(false), requiredSpec("title"),
            JsonNodeFactory.instance.objectNode());

        assertTrue(interceptor.before(request).isEmpty());
        verify(sourceResolver, never()).resolve(any(), any(), any(), any(), any(), any());
    }

    @Test
    void approvedWrite_shouldPass() {
        ToolInvokeRequest request = request(mock(ToolCallback.class), plainContext(true), requiredSpec("title"),
            JsonNodeFactory.instance.objectNode());

        assertTrue(interceptor.before(request).isEmpty());
        verify(sourceResolver, never()).resolve(any(), any(), any(), any(), any(), any());
    }

    @Test
    void emptyContract_shouldPass() {
        ToolCallback callback = mock(ToolCallback.class);
        ToolExecutionContext context = plainContext(false);

        assertTrue(interceptor.before(request(callback, context, null, JsonNodeFactory.instance.objectNode())).isEmpty());
        assertTrue(interceptor.before(request(callback, context, new ToolSpec(), JsonNodeFactory.instance.objectNode())).isEmpty());
        verify(sourceResolver, never()).resolve(any(), any(), any(), any(), any(), any());
    }

    @Test
    void constantPath_shouldSkipWithoutInjecting() {
        ArgSpec arg = new ArgSpec();
        arg.setConstant(JsonNodeFactory.instance.stringNode("fixed"));
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), spec("status", arg), args);

        assertTrue(interceptor.before(request).isEmpty());
        assertNull(args.get("status"));
        verify(sourceResolver, never()).resolve(any(), any(), any(), any(), any(), any());
    }

    @Test
    void syntheticModel_shouldReject() {
        when(sourceResolver.resolve(any(), any(), any(), any(), any(), any())).thenReturn(SourceType.MODEL);
        ObjectNode args = JsonNodeFactory.instance.objectNode().put("title", "made-up");
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), requiredSpec("title"), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_REJECTED, observation.errorCode());
        assertEquals(ModelHint.PARAM_NO_SYNTHETIC.text("path", "title"), observation.text());
        assertEquals(ModelHint.NEXT_ASK_OR_FAIL.text(), observation.next());
    }

    @Test
    void syntheticUserAllowed_shouldAskUser() {
        when(sourceResolver.resolve(any(), any(), any(), any(), any(), any())).thenReturn(SourceType.MODEL);
        ArgSpec arg = new ArgSpec();
        arg.setSources(List.of(SourceType.USER));
        ObjectNode args = JsonNodeFactory.instance.objectNode().put("title", "made-up");
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), spec("title", arg), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_ASK_USER, observation.errorCode());
        assertEquals(ModelHint.PARAM_ASK_USER.text("fields", "title"), observation.text());
        assertEquals(ModelHint.NEXT_ASK_USER.text(), observation.next());
    }

    @Test
    void missingRequired_shouldAskUser() {
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), requiredSpec("buyer"), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_ASK_USER, observation.errorCode());
        assertEquals(ModelHint.PARAM_ASK_USER.text("fields", "buyer"), observation.text());
        assertEquals(ModelHint.NEXT_ASK_USER.text(), observation.next());
    }

    @Test
    void missingScalar_shouldCallTool() {
        ArgSpec arg = new ArgSpec();
        MissingSpec missing = new MissingSpec();
        missing.setAction(MissingActionType.CALL_TOOL);
        missing.setTool("query_buyer");
        arg.setMissing(missing);
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), spec("buyer", arg), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_CALL_TOOL, observation.errorCode());
        assertEquals(ModelHint.PARAM_CALL_TOOL.text("path", "buyer", "tool", "query_buyer"), observation.text());
        assertEquals(ModelHint.NEXT_CALL_TOOL.text("tool", "query_buyer"), observation.next());
    }

    private static ToolSpec requiredSpec(String field) {
        return spec(field, new ArgSpec());
    }

    private static ToolSpec spec(String field, ArgSpec arg) {
        ToolSpec contract = new ToolSpec();
        contract.getArgs().put(field, arg);
        return contract;
    }

    private static ToolExecutionContext plainContext(boolean approved) {
        ToolExecutionContext context = mock(ToolExecutionContext.class);
        when(context.approvedWrite()).thenReturn(approved);
        return context;
    }

    private static ToolExecutionContext workingContext() {
        NodeScope scope = mock(NodeScope.class);
        when(scope.inputs()).thenReturn(Map.of());
        when(scope.outputs()).thenReturn(Map.of());
        TurnScope turn = mock(TurnScope.class);
        when(turn.shared()).thenReturn(Map.of());
        when(turn.sessionShared()).thenReturn(Map.of());
        when(turn.prior()).thenReturn(Optional.empty());
        when(turn.platform()).thenReturn(Platform.empty());
        GraphFrame frame = mock(GraphFrame.class);
        when(frame.turn()).thenReturn(turn);
        ToolExecutionContext context = mock(ToolExecutionContext.class);
        when(context.scope()).thenReturn(scope);
        when(context.getFrame()).thenReturn(frame);
        when(context.approvedWrite()).thenReturn(false);
        return context;
    }

    private static ToolInvokeRequest request(ToolCallback callback, ToolExecutionContext context,
                                             @Nullable ToolSpec contract, ObjectNode args) {
        ToolInvokeRequest request = mock(ToolInvokeRequest.class);
        when(request.toolCallback()).thenReturn(callback);
        when(request.context()).thenReturn(context);
        when(request.contract()).thenReturn(contract);
        when(request.args()).thenReturn(args);
        when(request.toolName()).thenReturn("save");
        when(request.working(any())).thenAnswer(invocation -> {
            Supplier<JsonNode> builder = invocation.getArgument(0);
            return builder.get();
        });
        return request;
    }
}
