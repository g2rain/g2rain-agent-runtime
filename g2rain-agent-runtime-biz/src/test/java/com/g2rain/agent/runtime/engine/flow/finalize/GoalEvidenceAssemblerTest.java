package com.g2rain.agent.runtime.engine.flow.finalize;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.NullNode;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link GoalEvidenceAssembler}：全文分配与 truncated 回退。
 *
 * @author alpha
 * @since 2026/11/22
 */
class GoalEvidenceAssemblerTest {

    /** P6：SUCCESS 且 businessOk=false → 不出现在 evidence。 */
    @Test
    void p6_calls_excludesBusinessFailure() {
        EvidenceHead failed = new EvidenceHead("e1", "save", SideEffect.WRITE, EvidenceStatus.SUCCESS,
            false, false, null, FailureKind.NONE, null, null, null, "业务失败摘要", null, List.of(), null, 1, "t", null);
        GoalEvidencePack pack = assemble(List.of(node("n1")), Map.of("n1", List.of(failed)), Map.of());

        assertThat(pack.nodes()).hasSize(1);
        assertThat(pack.nodes().getFirst().evidence()).isEmpty();
    }

    /** 节点引用的表格只带标题、总数和列名。 */
    @Test
    void tables_summaryOmitsRows() {
        TaskNode node = node("n1");
        node.setResultTables(List.of(new TableRef("e1", "data.list", "订单",
            List.of(new TableRef.Column("id", "编号"), new TableRef.Column("name", null)))));
        JsonNode payload = JsonCodecFactory.instance().str2node("{\"data\":{\"list\":[{\"id\":1,\"name\":\"a\"},{\"id\":2}]}}");

        GoalEvidencePack pack = assemble(List.of(node), Map.of(), Map.of("e1", payload));

        assertThat(pack.nodes().getFirst().tables()).containsExactly(
            new GoalNodeSummary.TableBrief("订单", 2, List.of("编号", "name")));
    }

    /** 节点有很多条成功证据时，只读取最近 evidencePerNodeMax 条的报文。 */
    @Test
    void candidates_readsOnlyRecentMaxPayloads() {
        RuntimeProperties properties = properties();
        properties.getGoalGate().setEvidencePerNodeMax(2);
        List<EvidenceHead> heads = List.of(
            success("e0", "lookup", "b0"),
            success("e1", "lookup", "b1"),
            success("e2", "lookup", "b2"),
            success("e3", "lookup", "b3")
        );
        AtomicInteger reads = new AtomicInteger();
        Map<String, JsonNode> payloads = Map.of(
            "e0", JsonNodeFactory.instance.objectNode().put("id", 0),
            "e1", JsonNodeFactory.instance.objectNode().put("id", 1),
            "e2", JsonNodeFactory.instance.objectNode().put("id", 2),
            "e3", JsonNodeFactory.instance.objectNode().put("id", 3)
        );

        GoalEvidencePack pack = assemble(properties, List.of(node("n1")), Map.of("n1", heads),
            evidenceId -> {
                reads.incrementAndGet();
                return Objects.requireNonNullElse(payloads.get(evidenceId), NullNode.getInstance());
            });

        assertThat(reads.get()).isEqualTo(2);
        assertThat(pack.nodes().getFirst().evidence()).extracting(GoalNodeSummary.Call::result)
            .allSatisfy(result -> assertThat(result).containsAnyOf("\"id\":2", "\"id\":3"));
        assertThat(pack.nodes().getFirst().evidence()).hasSize(2);
    }

    /** 预算足够时给完整报文。 */
    @Test
    void budgetEnough_givesFullPayload() {
        RuntimeProperties properties = properties();
        properties.getCapacity().setContextWindowTokens(10_000);
        EvidenceHead head = success("e1", "lookup", "brief");
        JsonNode payload = JsonNodeFactory.instance.objectNode().put("id", 1);

        GoalEvidencePack pack = assemble(properties, List.of(node("n1")), Map.of("n1", List.of(head)),
            Map.of("e1", payload));

        GoalNodeSummary.Call call = pack.nodes().getFirst().evidence().getFirst();
        assertThat(call.result()).contains("\"id\":1");
        assertThat(call.truncated()).isNull();
    }

    /** 预算不足时较旧的退回摘要并带 truncated；输出顺序不变。 */
    @Test
    void budgetTight_olderFallsBackToBrief_keepsOrder() {
        RuntimeProperties properties = properties();
        // 合计只够放下一条（约 14 token）；单条上限放得下
        properties.getCapacity().setContextWindowTokens(200);
        properties.getGoalGate().setEvidenceMaxRatio(0.1);
        properties.getReact().setItemMaxRatio(0.4);
        EvidenceHead older = success("e-old", "lookup", "brief-old");
        EvidenceHead newer = success("e-new", "lookup", "brief-new");
        JsonNode mid = JsonNodeFactory.instance.objectNode().put("body", "x".repeat(80));

        GoalEvidencePack pack = assemble(properties, List.of(node("n1")),
            Map.of("n1", List.of(older, newer)), Map.of("e-old", mid, "e-new", mid));

        List<GoalNodeSummary.Call> calls = pack.nodes().getFirst().evidence();
        assertThat(calls).hasSize(2);
        // 时间顺序：旧在前、新在后；从最新往前分配后，旧的退回摘要
        assertThat(calls.getFirst().truncated()).isEqualTo(Boolean.TRUE);
        assertThat(calls.getFirst().result()).isEqualTo("brief-old");
        assertThat(calls.get(1).truncated()).isNull();
        assertThat(calls.get(1).result()).contains("xxxx");
    }

    private static GoalEvidencePack assemble(List<TaskNode> nodes, Map<String, List<EvidenceHead>> evidence,
                                             Map<String, JsonNode> payloads) {
        return assemble(properties(), nodes, evidence, payloads);
    }

    private static GoalEvidencePack assemble(RuntimeProperties properties, List<TaskNode> nodes,
                                             Map<String, List<EvidenceHead>> evidence,
                                             Map<String, JsonNode> payloads) {
        return assemble(properties, nodes, evidence,
            evidenceId -> Objects.requireNonNullElse(payloads.get(evidenceId), NullNode.getInstance()));
    }

    private static GoalEvidencePack assemble(RuntimeProperties properties, List<TaskNode> nodes,
                                             Map<String, List<EvidenceHead>> evidence,
                                             Function<String, JsonNode> payloadOf) {
        TaskGraph graph = new TaskGraph();
        graph.setNodes(nodes);
        TaskMetadata meta = new TaskMetadata();
        meta.setGoalSummary("goal");
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(graph);
        when(turn.dialogue(anyInt())).thenReturn(List.of());
        when(turn.capacityFor(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        TurnContext ctx = new TurnContext(new TurnRequest(), turn);
        return GoalEvidenceAssembler.assemble(ctx, properties, new TokenMeter(properties),
            new CapabilityCatalog(List.of()),
            nodeId -> evidence.getOrDefault(nodeId, List.of()),
            payloadOf);
    }

    private static TaskNode node(String id) {
        TaskNode node = new TaskNode();
        node.setNodeId(id);
        node.setStatus(NodeStatus.DONE);
        return node;
    }

    private static EvidenceHead success(String id, String tool, String brief) {
        return new EvidenceHead(id, tool, SideEffect.NONE, EvidenceStatus.SUCCESS, true, false, null,
            FailureKind.NONE, null, null, null, brief, null, List.of(), null, 1, "t", null);
    }

    private static RuntimeProperties properties() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getCapacity().setEstimateMargin(0);
        return properties;
    }
}
