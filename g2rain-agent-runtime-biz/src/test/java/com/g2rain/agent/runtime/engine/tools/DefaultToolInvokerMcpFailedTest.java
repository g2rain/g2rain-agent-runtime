package com.g2rain.agent.runtime.engine.tools;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.Outcome;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.engine.state.repo.BlockRepository;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.support.mcp.McpToolCallback;
import com.g2rain.common.exception.BusinessException;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultToolInvoker} MCP 失败文案用例 Q3。
 *
 * @author alpha
 * @since 2026/11/22
 */
class DefaultToolInvokerMcpFailedTest {

    /** registry `_meta` 业务失败 → TOOL_BUSINESS_FAILED，data 为响应体，原因带错误码与信息。 */
    @Test
    void registryBusinessFailure_usesToolBusinessFailedWithData() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put(McpToolCallback.ARG_DATA, "{\"ok\":false}");
        args.put(McpToolCallback.ARG_CODE, "system.50001");
        args.put(McpToolCallback.ARG_MESSAGE, "分类不能为空");
        Observation observation = invoke(new BusinessException(RuntimeErrorCode.TOOL_BUSINESS_FAILED, args));

        assertThat(observation.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(observation.errorCode()).isEqualTo(RuntimeErrorCode.TOOL_BUSINESS_FAILED);
        assertThat(observation.text()).isEqualTo("业务失败 [system.50001]，业务系统返回：「分类不能为空」");
        assertThat(observation.data()).isNotNull();
        assertThat(observation.data().path("ok").asBoolean()).isFalse();
    }

    /** Q3：MCP 返回错误文本 → 观测原因为「工具执行出错，工具返回：「…」」。 */
    @Test
    void q3_mcpToolError_usesFencedMessage() {
        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn("search");
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(definition);
        when(callback.call(any(), any())).thenThrow(new BusinessException(RuntimeErrorCode.MCP_TOOL_ERROR, "上游 boom"));

        ToolExecutionContext context = mock(ToolExecutionContext.class);
        NodeScope scope = mock(NodeScope.class);
        TurnScope turn = mock(TurnScope.class);
        when(context.claimTarget(any())).thenReturn(false);
        when(context.getTaskId()).thenReturn("task-1");
        when(context.getNodeId()).thenReturn("node-1");
        when(context.getSkillKey()).thenReturn("cms.article");
        when(context.getSkill()).thenReturn(null);
        when(context.contract()).thenReturn(null);
        when(context.scope()).thenReturn(scope);
        when(scope.rounds()).thenReturn(1);
        when(scope.turn()).thenReturn(turn);
        when(turn.traceId()).thenReturn("trace-1");

        ToolEvents toolEvents = mock(ToolEvents.class);
        when(toolEvents.started(any())).thenReturn("step");
        DefaultToolInvoker invoker = new DefaultToolInvoker(List.of(), toolEvents, new RuntimeProperties(),
            mock(BlockRepository.class), new TokenMeter(new RuntimeProperties()));

        Observation observation = invoker.invoke(new ToolInvokeRequest(context, callback, "{}"));

        assertThat(observation.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(observation.errorCode()).isEqualTo(RuntimeErrorCode.MCP_TOOL_ERROR);
        assertThat(observation.text()).isEqualTo("工具执行出错，工具返回：「上游 boom」");
    }

    /** -32013 不存在：执行前拒绝，写工具证据 FAILED。 */
    @Test
    void notFoundWriteToolIsToolErrorFailed() {
        Observation observation = invoke(mcpError(-32013));
        assertThat(observation.errorCode()).isEqualTo(RuntimeErrorCode.MCP_TOOL_ERROR);
        assertThat(observation.text()).isEqualTo("工具执行出错，工具返回：「boom」");
        assertThat(ToolErrors.statusOf(observation, SideEffect.WRITE)).isEqualTo(EvidenceStatus.FAILED);
    }

    /** -32602 参数无效。 */
    @Test
    void invalidParams() {
        assertThat(invoke(mcpError(-32602)).errorCode()).isEqualTo(RuntimeErrorCode.MCP_INVALID_PARAMS);
    }

    /** -32601 方法不存在：执行前拒绝。 */
    @Test
    void methodNotFoundIsToolError() {
        assertThat(invoke(mcpError(-32601)).errorCode()).isEqualTo(RuntimeErrorCode.MCP_TOOL_ERROR);
    }

    /** -32021 请求体过大。 */
    @Test
    void payloadTooLargeIsInvalidParams() {
        assertThat(invoke(mcpError(-32021)).errorCode()).isEqualTo(RuntimeErrorCode.MCP_INVALID_PARAMS);
    }

    /** -32603、-32018、-32022：写工具证据 UNKNOWN。 */
    @Test
    void rpcFailuresOnWriteAreUnknown() {
        assertRpcUnknown(-32603);
        assertRpcUnknown(-32018);
        assertRpcUnknown(-32022);
    }

    /** 表外错误码按内部错误归入协议层失败。 */
    @Test
    void unknownCodeIsRpcError() {
        assertThat(invoke(mcpError(-32099)).errorCode()).isEqualTo(RuntimeErrorCode.MCP_RPC_ERROR);
    }

    private static void assertRpcUnknown(int code) {
        Observation observation = invoke(mcpError(code));
        assertThat(observation.errorCode()).isEqualTo(RuntimeErrorCode.MCP_RPC_ERROR);
        assertThat(ToolErrors.statusOf(observation, SideEffect.WRITE)).isEqualTo(EvidenceStatus.UNKNOWN);
    }

    private static McpError mcpError(int code) {
        return new McpError(new McpSchema.JSONRPCResponse.JSONRPCError(code, "boom", null));
    }

    private static Observation invoke(RuntimeException failure) {
        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn("search");
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(definition);
        when(callback.call(any(), any())).thenThrow(failure);

        ToolExecutionContext context = mock(ToolExecutionContext.class);
        NodeScope scope = mock(NodeScope.class);
        TurnScope turn = mock(TurnScope.class);
        when(context.claimTarget(any())).thenReturn(false);
        when(context.getTaskId()).thenReturn("task-1");
        when(context.getNodeId()).thenReturn("node-1");
        when(context.getSkillKey()).thenReturn("cms.article");
        when(context.getSkill()).thenReturn(null);
        when(context.contract()).thenReturn(null);
        when(context.scope()).thenReturn(scope);
        when(scope.rounds()).thenReturn(1);
        when(scope.turn()).thenReturn(turn);
        when(turn.traceId()).thenReturn("trace-1");

        ToolEvents toolEvents = mock(ToolEvents.class);
        when(toolEvents.started(any())).thenReturn("step");
        DefaultToolInvoker invoker = new DefaultToolInvoker(List.of(), toolEvents, new RuntimeProperties(),
            mock(BlockRepository.class), new TokenMeter(new RuntimeProperties()));
        return invoker.invoke(new ToolInvokeRequest(context, callback, "{}"));
    }
}
