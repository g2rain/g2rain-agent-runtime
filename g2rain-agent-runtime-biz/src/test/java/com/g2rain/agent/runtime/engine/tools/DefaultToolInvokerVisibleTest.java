package com.g2rain.agent.runtime.engine.tools;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.engine.state.repo.BlockRepository;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.JsonNode;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultToolInvoker} 给模型的成功报文：未超限原样，超限改为证据视图。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DefaultToolInvokerVisibleTest {

    @Test
    void smallPayloadStaysAsIs() {
        String payload = "{\"ok\":true}";

        Observation observation = invoke(payload, new RuntimeProperties());

        assertThat(observation.message()).isEqualTo(payload);
    }

    @Test
    void largePayloadBecomesEvidenceView() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getCapacity().setContextWindowTokens(1);
        ToolInvokeRequest request = requestOf("{\"ok\":true,\"note\":\"payload\"}");
        Observation observation = invoker(properties).invoke(request);

        JsonNode view = JsonCodecFactory.instance().str2node(observation.message());
        assertThat(view.get(EvidenceView.EVIDENCE_ID).asString()).isEqualTo(request.callId());
        assertThat(view.get(EvidenceView.PARTIAL).asBoolean()).isTrue();
        assertThat(view.has(EvidenceView.SHAPE)).isTrue();
        assertThat(view.has(EvidenceView.LENGTH)).isTrue();
        assertThat(view.has("preview")).isFalse();
        assertThat(view.has(EvidenceView.READ)).isTrue();
    }

    @Test
    void modelWindowFromTurnCapacityForcesEvidenceView() {
        RuntimeProperties properties = new RuntimeProperties();
        ToolInvokeRequest request = requestOf("{\"ok\":true,\"note\":\"payload\"}",
            new ModelCapacity(1, null, null, null));
        Observation observation = invoker(properties).invoke(request);

        JsonNode view = JsonCodecFactory.instance().str2node(observation.message());
        assertThat(view.get(EvidenceView.PARTIAL).asBoolean()).isTrue();
        assertThat(view.has(EvidenceView.LENGTH)).isTrue();
        assertThat(view.has("preview")).isFalse();
    }

    /**
     * @param payload    工具返回
     * @param properties 运行时配置
     * @return 观测
     */
    private static Observation invoke(String payload, RuntimeProperties properties) {
        return invoker(properties).invoke(requestOf(payload));
    }

    /**
     * @param properties 运行时配置
     * @return 调用器
     */
    private static DefaultToolInvoker invoker(RuntimeProperties properties) {
        ToolEvents toolEvents = mock(ToolEvents.class);
        when(toolEvents.started(any())).thenReturn("step");
        return new DefaultToolInvoker(List.of(), toolEvents, properties, mock(BlockRepository.class),
            new TokenMeter(properties));
    }

    /**
     * @param payload 工具返回
     * @return 调用请求；回调按此原文成功返回
     */
    private static ToolInvokeRequest requestOf(String payload) {
        return requestOf(payload, null);
    }

    /**
     * @param payload  工具返回
     * @param capacity 本轮模型容量；空则回落到配置窗口
     * @return 调用请求；回调按此原文成功返回
     */
    private static ToolInvokeRequest requestOf(String payload, ModelCapacity capacity) {
        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn("lookup");
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(definition);
        when(callback.call(any(), any())).thenReturn(payload);

        ToolExecutionContext context = mock(ToolExecutionContext.class);
        NodeScope scope = mock(NodeScope.class);
        TurnScope turn = mock(TurnScope.class);
        GraphFrame frame = mock(GraphFrame.class);
        when(context.claimTarget(any())).thenReturn(false);
        when(context.getTaskId()).thenReturn("task-1");
        when(context.getNodeId()).thenReturn("node-1");
        when(context.getSkillKey()).thenReturn("demo.skill");
        when(context.contract()).thenReturn(null);
        when(context.scope()).thenReturn(scope);
        when(context.getFrame()).thenReturn(frame);
        when(scope.rounds()).thenReturn(1);
        when(scope.turn()).thenReturn(turn);
        when(frame.turn()).thenReturn(turn);
        when(frame.model()).thenReturn("demo-model");
        when(turn.capacityFor("demo-model")).thenReturn(capacity);
        when(turn.traceId()).thenReturn("trace-1");
        return new ToolInvokeRequest(context, callback, "{}");
    }
}
