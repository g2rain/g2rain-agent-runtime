package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.ArgSpec;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.spec.ValueRef;
import com.g2rain.agent.runtime.support.mcp.McpToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ArgPolicyInterceptor} 入参收窄与必填校验验收。
 *
 * @author alpha
 * @since 2026/12/10
 */
class ArgPolicyInterceptorTest {

    private static final String TITLE_SCHEMA =
        "{\"type\":\"object\",\"properties\":{\"title\":{\"type\":\"string\"}},\"required\":[\"title\"]}";

    private final ArgPolicyInterceptor interceptor = new ArgPolicyInterceptor();

    @Test
    void builtin_shouldPass() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolInvokeRequest request = request(
            new BuiltinToolCallback(delegate, BuiltinToolCategory.CONTROL, BuiltinToolAction.FINISH, RuntimeMessage.STEP_FINISH),
            context(false), "{}", null);

        assertTrue(interceptor.before(request).isEmpty());
        verify(request, never()).args(any());
    }

    @Test
    void approvedWrite_shouldPass() {
        ToolInvokeRequest request = request(callback(TITLE_SCHEMA), context(true), "{}", null);

        assertTrue(interceptor.before(request).isEmpty());
        verify(request, never()).args(any());
    }

    @Test
    void invalidJson_shouldRejectArgJsonInvalid() {
        ToolInvokeRequest request = request(callback(TITLE_SCHEMA), context(false), "{", null);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.ARG_JSON_INVALID, observation.errorCode());
        assertTrue(observation.text().startsWith("入参 JSON 非法："));
        assertEquals(ModelHint.NEXT_FIX_ARGS.text(), observation.next());
        verify(request, never()).args(any());
    }

    @Test
    void nonObject_shouldRejectArgNotObject() {
        ToolInvokeRequest request = request(callback(TITLE_SCHEMA), context(false), "[1]", null);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.ARG_REJECTED, observation.errorCode());
        assertEquals(ModelHint.ARG_NOT_OBJECT.text(), observation.text());
        assertEquals(ModelHint.NEXT_FIX_ARGS.text(), observation.next());
        verify(request, never()).args(any());
    }

    @Test
    void missingRequired_shouldReject() {
        ToolSpec contract = new ToolSpec();
        contract.getArgs().put("title", new ArgSpec());
        ToolInvokeRequest request = request(callback(TITLE_SCHEMA), context(false), "{}", contract);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.ARG_REJECTED, observation.errorCode());
        assertEquals(ModelHint.ARG_MISSING_REQUIRED.text("fields", "title"), observation.text());
        assertEquals(ModelHint.NEXT_FILL_ARGS.text(), observation.next());
        verify(request, never()).args(any());
    }

    @Test
    void blankArgs_shouldRejectMissingRequired() {
        ToolInvokeRequest request = request(callback(TITLE_SCHEMA), context(false), "   ", null);

        Observation observation = interceptor.before(request).orElseThrow();
        assertEquals(RuntimeErrorCode.ARG_REJECTED, observation.errorCode());
        assertEquals(ModelHint.ARG_MISSING_REQUIRED.text("fields", "title"), observation.text());
        verify(request, never()).args(any());
    }

    @Test
    void valueRef_shouldCountAsBound() {
        assertBoundPass(valueRefSpec());
    }

    @Test
    void constant_shouldCountAsBound() {
        ArgSpec arg = new ArgSpec();
        arg.setConstant(JsonNodeFactory.instance.stringNode("fixed"));
        assertBoundPass(spec("title", arg));
    }

    @Test
    void validObject_shouldPassAndStoreArgs() {
        ToolInvokeRequest request = request(callback(TITLE_SCHEMA), context(false), "{\"title\":\"hello\"}", null);

        assertTrue(interceptor.before(request).isEmpty());
        ArgumentCaptor<ObjectNode> captor = ArgumentCaptor.forClass(ObjectNode.class);
        verify(request).args(captor.capture());
        assertEquals("hello", captor.getValue().get("title").asString());
    }

    private void assertBoundPass(ToolSpec contract) {
        ToolInvokeRequest request = request(callback(TITLE_SCHEMA), context(false), "{}", contract);

        assertTrue(interceptor.before(request).isEmpty());
        verify(request).args(any(ObjectNode.class));
    }

    private static ToolSpec valueRefSpec() {
        ArgSpec arg = new ArgSpec();
        arg.setValueRef(new ValueRef(ValueRef.Bag.INPUTS, "title"));
        return spec("title", arg);
    }

    private static ToolSpec spec(String field, ArgSpec arg) {
        ToolSpec contract = new ToolSpec();
        contract.getArgs().put(field, arg);
        return contract;
    }

    private static ToolExecutionContext context(boolean approved) {
        ToolExecutionContext context = mock(ToolExecutionContext.class);
        when(context.approvedWrite()).thenReturn(approved);
        return context;
    }

    private static ToolCallback callback(String schema) {
        JsonCodec codec = JsonCodecFactory.instance();
        Map<String, Object> parsed = codec.str2map(schema);
        Map<String, Object> inputSchema = Objects.isNull(parsed) ? Map.of() : parsed;
        McpSchema.Tool tool = McpSchema.Tool.builder("save", inputSchema).build();
        return new McpToolCallback(mock(McpSyncClient.class), tool);
    }

    private static ToolInvokeRequest request(ToolCallback callback, ToolExecutionContext context, String raw,
                                             ToolSpec contract) {
        ToolInvokeRequest request = mock(ToolInvokeRequest.class);
        when(request.toolCallback()).thenReturn(callback);
        when(request.context()).thenReturn(context);
        when(request.rawArguments()).thenReturn(raw);
        when(request.contract()).thenReturn(contract);
        when(request.toolName()).thenReturn("save");
        return request;
    }
}
