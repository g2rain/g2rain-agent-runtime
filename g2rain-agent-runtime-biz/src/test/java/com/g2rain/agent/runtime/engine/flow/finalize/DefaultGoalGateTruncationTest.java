package com.g2rain.agent.runtime.engine.flow.finalize;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;

import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultGoalGate}：结论超限改为引用；引用标记仍能还原完整结论。
 *
 * @author alpha
 * @since 2026/11/22
 */
class DefaultGoalGateTruncationTest {

    /** 结论超限时没有 result，有 ref 和 truncated。 */
    @Test
    void resultOverLimit_refOnlyWithTruncated() {
        RuntimeProperties properties = tightWindow();
        String result = "x".repeat(400);
        JsonNode node = captureNodeView(properties, result);
        assertThat(node.get("truncated").asBoolean()).isTrue();
        assertThat(node.get("result")).isNull();
        assertThat(node.get("ref").asString()).isEqualTo("[[result:1]]");
    }

    /** 结论未超限 → 有 result，没有 truncated。 */
    @Test
    void resultWithinLimit_omitsTruncated() {
        RuntimeProperties properties = tightWindow();
        JsonNode node = captureNodeView(properties, "short");
        assertThat(node.get("truncated")).isNull();
        assertThat(node.get("result").asString()).isEqualTo("short");
    }

    /** 答复中的引用标记替换为完整结论。 */
    @Test
    void refInReply_expandsToFullResult() {
        RuntimeProperties properties = tightWindow();
        String result = "x".repeat(400);
        ModelGateway gateway = gateway("前言\\n[[result:1]]");
        String reply = gate(properties, gateway).present(context(result), null, true);
        assertThat(reply).isEqualTo("前言\n" + result);
    }

    /** 有结论的节点在核验输入中带引用标记。 */
    @Test
    void nodeView_carriesRef() {
        JsonNode node = captureNodeView(tightWindow(), "short");
        assertThat(node.get("ref").asString()).isEqualTo("[[result:1]]");
    }

    private static JsonNode captureNodeView(RuntimeProperties properties, String result) {
        ModelGateway gateway = gateway("ok");
        gate(properties, gateway).present(context(result), null, true);

        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(gateway).chatObject(any(), any(), captor.capture(), any());
        String user = captor.getValue().getMessages().get(1).getContent();
        int from = user.indexOf("<input>") + "<input>".length();
        int to = user.indexOf("</input>");
        return JsonCodecFactory.instance().str2node(user.substring(from, to).trim()).get("nodes").get(0);
    }

    private static ModelGateway gateway(String finalMessage) {
        ModelGateway gateway = mock(ModelGateway.class);
        doReturn(new DefaultGoalGate.GoalGateAnswer(true, finalMessage))
            .when(gateway).chatObject(any(), any(), any(), eq(DefaultGoalGate.GoalGateAnswer.class));
        return gateway;
    }

    private static DefaultGoalGate gate(RuntimeProperties properties, ModelGateway gateway) {
        StepEvents stepEvents = mock(StepEvents.class);
        when(stepEvents.start(any(), any())).thenReturn("step");
        RuntimeStateFacade stateFacade = mock(RuntimeStateFacade.class);
        when(stateFacade.evidenceOf(any(), any())).thenReturn(List.of());
        return new DefaultGoalGate(properties, gateway, stepEvents, stateFacade, new PromptClock(),
            new TokenMeter(properties), new CapabilityCatalog(List.of()));
    }

    private static TurnContext context(String result) {
        TaskNode a = node("a", result);
        TaskNode b = node("b", "other");
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(a, b));
        TaskMetadata meta = new TaskMetadata();
        meta.setGoalSummary("goal");
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(graph);
        when(turn.dialogue(org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of());
        when(turn.zone()).thenReturn(ZoneId.systemDefault());
        when(turn.capacityFor(org.mockito.ArgumentMatchers.any())).thenReturn(null);

        return new TurnContext(new TurnRequest(), turn);
    }

    private static TaskNode node(String id, String result) {
        TaskNode node = new TaskNode();
        node.setNodeId(id);
        node.setTitle(id);
        node.setStatus(NodeStatus.DONE);
        node.setResult(result);
        return node;
    }

    private static RuntimeProperties tightWindow() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getGoalGate().setEnabled(true);
        properties.getCapacity().setContextWindowTokens(100);
        properties.getCapacity().setEstimateMargin(0);
        properties.getReact().setItemMaxRatio(0.15);
        return properties;
    }
}
