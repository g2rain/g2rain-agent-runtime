package com.g2rain.agent.runtime.engine.tools.finish;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.state.DefaultNodeScope;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.EntityExtractor;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.NullNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * finish 的 tables 校验。
 *
 * @author alpha
 * @since 2026/12/8
 */
class NodeFinisherTablesTest {

    private static final List<TableRef.Column> COLUMNS = List.of(new TableRef.Column("id", "编号"));

    private EvidenceReader evidenceReader;

    private RuntimeStateFacade stateFacade;

    private NodeFinisher finisher;

    @BeforeEach
    void setUp() {
        FinishPolicy finishPolicy = mock(FinishPolicy.class);
        when(finishPolicy.evaluate(any())).thenReturn(FinishDecision.allow());
        evidenceReader = mock(EvidenceReader.class);
        stateFacade = mock(RuntimeStateFacade.class);
        RuntimeProperties properties = new RuntimeProperties();
        properties.getReact().setFinishTablesMax(3);
        finisher = new NodeFinisher(finishPolicy, mock(EntityExtractor.class), evidenceReader, stateFacade, properties);
    }

    /** 证据可达且路径是数组：写入节点并完成。 */
    @Test
    void validArray_finishes() {
        ToolExecutionContext ctx = context();
        when(evidenceReader.reachable(ctx, "e1")).thenReturn(true);
        when(stateFacade.payload(any(), eq("t1"), eq("e1")))
            .thenReturn(JsonCodecFactory.instance().str2node("{\"data\":{\"list\":[{\"id\":1}]}}"));

        assertThat(finisher.finish(ctx, "共 1 条", List.of(new TableRef("e1", "data.list", "订单", COLUMNS)))).isTrue();
        assertThat(ctx.getNodeStatus()).isEqualTo(NodeStatus.DONE);
        assertThat(ctx.getNode().getResultTables()).containsExactly(new TableRef("e1", "data.list", "订单", COLUMNS));
    }

    /** 路径取到对象也算一张表。 */
    @Test
    void validObject_finishes() {
        ToolExecutionContext ctx = context();
        when(evidenceReader.reachable(ctx, "e1")).thenReturn(true);
        when(stateFacade.payload(any(), eq("t1"), eq("e1")))
            .thenReturn(JsonCodecFactory.instance().str2node("{\"data\":{\"id\":1}}"));

        assertThat(finisher.finish(ctx, "已找到", List.of(new TableRef("e1", "data", null, COLUMNS)))).isTrue();
        assertThat(ctx.getNode().getResultTables()).hasSize(1);
    }

    /** 超过条数上限：拒绝且不完成。 */
    @Test
    void tooMany_rejects() {
        ToolExecutionContext ctx = context();
        List<TableRef> tables = List.of(
            new TableRef("e1", "data", null, COLUMNS),
            new TableRef("e2", "data", null, COLUMNS),
            new TableRef("e3", "data", null, COLUMNS),
            new TableRef("e4", "data", null, COLUMNS)
        );

        assertThatThrownBy(() -> finisher.finish(ctx, "太多", tables))
            .isInstanceOf(ToolRejectedException.class)
            .satisfies(error -> {
                ToolRejectedException ex = (ToolRejectedException) error;
                assertThat(ex.getErrorCode()).isEqualTo(RuntimeErrorCode.FINISH_TABLE_INVALID.code());
                assertThat(ex.next()).isEqualTo(ModelHint.NEXT_FINISH_TABLE_COUNT.text());
            });
        assertThat(ctx.getNodeStatus()).isEqualTo(NodeStatus.RUNNING);
        assertThat(ctx.getNode().getResultTables()).isEmpty();
    }

    /** 证据不可达：拒绝。 */
    @Test
    void unreachable_rejects() {
        ToolExecutionContext ctx = context();
        when(evidenceReader.reachable(ctx, "e-miss")).thenReturn(false);

        assertThatThrownBy(() -> finisher.finish(ctx, "没有", List.of(new TableRef("e-miss", "data", null, COLUMNS))))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).next())
            .isEqualTo(ModelHint.NEXT_FINISH_TABLE_REACHABLE.text());
        assertThat(ctx.getNodeStatus()).isEqualTo(NodeStatus.RUNNING);
    }

    /** 路径取到标量：拒绝。 */
    @Test
    void scalarPath_rejects() {
        ToolExecutionContext ctx = context();
        when(evidenceReader.reachable(ctx, "e1")).thenReturn(true);
        when(stateFacade.payload(any(), eq("t1"), eq("e1")))
            .thenReturn(JsonCodecFactory.instance().str2node("{\"n\":1}"));

        assertThatThrownBy(() -> finisher.finish(ctx, "不是表", List.of(new TableRef("e1", "n", null, COLUMNS))))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).next())
            .isEqualTo(ModelHint.NEXT_FINISH_TABLE_PATH.text());
        assertThat(ctx.getNodeStatus()).isEqualTo(NodeStatus.RUNNING);
    }

    /** 没有指定列，或字段不在数据中：拒绝，并给出可选字段。 */
    @Test
    void invalidColumns_rejects() {
        ToolExecutionContext ctx = context();
        when(evidenceReader.reachable(ctx, "e1")).thenReturn(true);
        when(stateFacade.payload(any(), eq("t1"), eq("e1")))
            .thenReturn(JsonCodecFactory.instance().str2node("{\"data\":[{\"id\":1,\"name\":\"示例\"}]}"));

        for (List<TableRef.Column> columns : List.of(List.<TableRef.Column>of(),
            List.of(new TableRef.Column("missing", "没有的字段")))) {
            assertThatThrownBy(() -> finisher.finish(ctx, "列不对", List.of(new TableRef("e1", "data", null, columns))))
                .isInstanceOf(ToolRejectedException.class)
                .extracting(ex -> ((ToolRejectedException) ex).next())
                .isEqualTo(ModelHint.NEXT_FINISH_TABLE_COLUMNS.text("fields", "id, name"));
        }
        assertThat(ctx.getNodeStatus()).isEqualTo(NodeStatus.RUNNING);
    }

    /** 报文缺失：拒绝。 */
    @Test
    void missingPayload_rejects() {
        ToolExecutionContext ctx = context();
        when(evidenceReader.reachable(ctx, "e1")).thenReturn(true);
        when(stateFacade.payload(any(), eq("t1"), eq("e1"))).thenReturn(NullNode.getInstance());

        assertThatThrownBy(() -> finisher.finish(ctx, "空", List.of(new TableRef("e1", "", null, COLUMNS))))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).next())
            .isEqualTo(ModelHint.NEXT_FINISH_TABLE_PATH.text());
    }

    /** evidenceId 空白：拒绝。 */
    @Test
    void blankEvidence_rejects() {
        ToolExecutionContext ctx = context();

        assertThatThrownBy(() -> finisher.finish(ctx, "空id", List.of(new TableRef(" ", "data", null, COLUMNS))))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).next())
            .isEqualTo(ModelHint.NEXT_FINISH_TABLE_EVIDENCE.text());
        assertThat(ctx.getNodeStatus()).isEqualTo(NodeStatus.RUNNING);
    }

    private static ToolExecutionContext context() {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setConversationId("c1");
        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        ConversationFence fence = new ConversationFence("c1", "u1", "t1", 1L, "trace", System.currentTimeMillis());
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            meta, graph, null, new HashMap<>(), null, new HashMap<>(), 60);
        DefaultNodeScope scope = new DefaultNodeScope(turn, "n1", Map.of(), new HashMap<>(), Map.of(), List.of(), List.of(), 0, 0);
        GraphFrame frame = new GraphFrame(turn, List.of(), null, null, null, null, null);
        return new ToolExecutionContext(frame, node, scope);
    }
}
