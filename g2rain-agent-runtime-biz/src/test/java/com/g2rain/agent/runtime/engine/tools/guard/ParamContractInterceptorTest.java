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
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.spec.ValueRef;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import org.junit.jupiter.api.Test;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;
import java.util.Objects;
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
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), writeSpec("title", new ArgSpec()), args);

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
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), writeSpec("title", arg), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_ASK_USER, observation.errorCode());
        assertEquals(ModelHint.PARAM_ASK_USER.text("fields", "title"), observation.text());
        assertEquals(ModelHint.NEXT_ASK_USER.text(), observation.next());
    }

    @Test
    void query_untrustedSource_shouldPassWithoutResolve() {
        ObjectNode args = JsonNodeFactory.instance.objectNode().put("keyword", "made-up");
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), requiredSpec("keyword"), args);

        assertTrue(interceptor.before(request).isEmpty());
        verify(sourceResolver, never()).resolve(any(), any(), any(), any(), any(), any());
    }

    @Test
    void query_missingRequired_shouldReject() {
        ArgSpec arg = new ArgSpec();
        MissingSpec missing = new MissingSpec();
        missing.setAction(MissingActionType.FAIL);
        missing.setMessage("须提供关键词");
        arg.setMissing(missing);
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), spec("keyword", arg), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_FAIL, observation.errorCode());
        assertEquals("须提供关键词", observation.text());
        assertEquals(ModelHint.NEXT_FAIL.text(), observation.next());
    }

    @Test
    void query_arrayLongerThanSource_shouldPass() {
        ToolInvokeRequest request = arrayLengthRequest(false, 2, 1);

        assertTrue(interceptor.before(request).isEmpty());
        verify(sourceResolver, never()).resolve(any(), any(), any(), any(), any(), any());
    }

    @Test
    void write_arrayLongerThanSource_shouldReject() {
        ToolInvokeRequest request = arrayLengthRequest(true, 2, 1);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_REJECTED, observation.errorCode());
        assertEquals(ModelHint.PARAM_ARRAY_LEN_MISMATCH.text("target", "2", "working", "1"), observation.text());
        assertEquals(ModelHint.NEXT_ALIGN_ROWS.text(), observation.next());
    }

    @Test
    void query_enumInvalid_shouldRejectWithValues() {
        ArgSpec arg = new ArgSpec();
        arg.setEnumValues(List.of("OPEN", "CLOSED"));
        ObjectNode args = JsonNodeFactory.instance.objectNode().put("status", "UNKNOWN");
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), spec("status", arg), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.ARG_REJECTED, observation.errorCode());
        assertEquals(ModelHint.PARAM_ENUM_INVALID.text("path", "status", "values", "OPEN,CLOSED"), observation.text());
        assertEquals(ModelHint.NEXT_FIX_ARGS.text(), observation.next());
    }

    @Test
    void write_trustedButEnumInvalid_shouldReject() {
        when(sourceResolver.resolve(any(), any(), any(), any(), any(), any())).thenReturn(SourceType.USER);
        ArgSpec arg = new ArgSpec();
        arg.setSources(List.of(SourceType.USER));
        arg.setEnumValues(List.of("OPEN", "CLOSED"));
        ObjectNode args = JsonNodeFactory.instance.objectNode().put("status", "UNKNOWN");
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), writeSpec("status", arg), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.ARG_REJECTED, observation.errorCode());
        assertEquals(ModelHint.PARAM_ENUM_INVALID.text("path", "status", "values", "OPEN,CLOSED"), observation.text());
        assertEquals(ModelHint.NEXT_FIX_ARGS.text(), observation.next());
    }

    @Test
    void arrayCallTool_allPresent_shouldPass() {
        ArgSpec arg = callToolArrayArg();
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        args.putArray("tagIds").add("1").add("2");
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), spec("tagIds[]", arg), args);

        assertTrue(interceptor.before(request).isEmpty());
    }

    @Test
    void arrayCallTool_missingItem_shouldCallTool() {
        ArgSpec arg = callToolArrayArg();
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        args.putArray("tagIds").add("1").addNull();
        ToolInvokeRequest request = request(mock(ToolCallback.class), workingContext(), spec("tagIds[]", arg), args);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.PARAM_PROVENANCE_CALL_TOOL, observation.errorCode());
        assertEquals(ModelHint.PARAM_COLLECTION_CALL_TOOL.text("path", "tagIds[1]", "tool", "query_tags"),
            observation.text());
        assertEquals(ModelHint.NEXT_CALL_TOOL.text("tool", "query_tags"), observation.next());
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

    private static ToolSpec writeSpec(String field, ArgSpec arg) {
        ToolSpec contract = spec(field, arg);
        contract.setSideEffect(SideEffect.WRITE);
        return contract;
    }

    private static ArgSpec callToolArrayArg() {
        ArgSpec arg = new ArgSpec();
        MissingSpec missing = new MissingSpec();
        missing.setAction(MissingActionType.CALL_TOOL);
        missing.setTool("query_tags");
        arg.setMissing(missing);
        return arg;
    }

    private static ToolInvokeRequest arrayLengthRequest(boolean write, int argSize, int workingSize) {
        ArgSpec arg = new ArgSpec();
        arg.setValueRef(new ValueRef(ValueRef.Bag.INPUTS, "tagIds"));
        arg.setSources(List.of(SourceType.MODEL));
        ObjectNode args = JsonNodeFactory.instance.objectNode();
        ArrayNode argItems = args.putArray("tagIds");
        for (int i = 0; i < argSize; i++) {
            argItems.add("id-" + i);
        }
        ObjectNode working = JsonNodeFactory.instance.objectNode();
        ArrayNode workingItems = working.putObject("inputs").putArray("tagIds");
        for (int i = 0; i < workingSize; i++) {
            workingItems.add("id-" + i);
        }
        ToolSpec contract = write ? writeSpec("tagIds[]", arg) : spec("tagIds[]", arg);
        return request(mock(ToolCallback.class), workingContext(), contract, args, working);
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
        return request(callback, context, contract, args, null);
    }

    private static ToolInvokeRequest request(ToolCallback callback, ToolExecutionContext context,
                                             @Nullable ToolSpec contract, ObjectNode args, @Nullable JsonNode working) {
        ToolInvokeRequest request = mock(ToolInvokeRequest.class);
        when(request.toolCallback()).thenReturn(callback);
        when(request.context()).thenReturn(context);
        when(request.contract()).thenReturn(contract);
        when(request.args()).thenReturn(args);
        when(request.writes()).thenReturn(Objects.nonNull(contract) && contract.writes());
        when(request.toolName()).thenReturn("save");
        if (Objects.nonNull(working)) {
            when(request.working(any())).thenReturn(working);
        } else {
            when(request.working(any())).thenAnswer(invocation -> {
                Supplier<JsonNode> builder = invocation.getArgument(0);
                return builder.get();
            });
        }
        return request;
    }
}
