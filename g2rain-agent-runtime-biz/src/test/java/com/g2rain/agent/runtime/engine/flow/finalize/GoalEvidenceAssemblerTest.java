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
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link GoalEvidenceAssembler} 用例 P6。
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
        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        node.setStatus(NodeStatus.DONE);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        TaskMetadata meta = new TaskMetadata();
        meta.setGoalSummary("goal");
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(graph);
        when(turn.dialogue(anyInt())).thenReturn(List.of());
        TurnContext ctx = new TurnContext(new TurnRequest(), turn);

        GoalEvidencePack pack = GoalEvidenceAssembler.assemble(ctx, new RuntimeProperties.GoalGate(),
            _ -> List.of(failed), _ -> NullNode.getInstance());

        assertThat(pack.nodes()).hasSize(1);
        assertThat(pack.nodes().getFirst().evidence()).isEmpty();
    }

    /** 节点引用的表格只带标题、总数和列名。 */
    @Test
    void tables_summaryOmitsRows() {
        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        node.setStatus(NodeStatus.DONE);
        node.setResultTables(List.of(new TableRef("e1", "data.list", "订单",
            List.of(new TableRef.Column("id", "编号"), new TableRef.Column("name", null)))));
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        TaskMetadata meta = new TaskMetadata();
        meta.setGoalSummary("goal");
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(graph);
        when(turn.dialogue(anyInt())).thenReturn(List.of());
        TurnContext ctx = new TurnContext(new TurnRequest(), turn);
        JsonNode payload = JsonCodecFactory.instance().str2node("{\"data\":{\"list\":[{\"id\":1,\"name\":\"a\"},{\"id\":2}]}}");

        GoalEvidencePack pack = GoalEvidenceAssembler.assemble(ctx, new RuntimeProperties.GoalGate(),
            _ -> List.of(), evidenceId -> Objects.equals(evidenceId, "e1") ? payload : NullNode.getInstance());

        assertThat(pack.nodes().getFirst().tables()).containsExactly(
            new GoalNodeSummary.TableBrief("订单", 2, List.of("编号", "name")));
    }
}
