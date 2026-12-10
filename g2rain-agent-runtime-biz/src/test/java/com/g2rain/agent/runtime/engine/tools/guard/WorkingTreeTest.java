package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.Platform;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link WorkingTree}：prior 袋按 seenAt 取同类最近实体。
 *
 * @author alpha
 * @since 2026/12/10
 */
class WorkingTreeTest {

    /**
     * 同类两个实体：插入顺序与 seenAt 先后相反时，类型名别名指向 seenAt 最大者。
     */
    @Test
    void prior_sameType_aliasPointsToMaxSeenAt() {
        LinkedHashMap<String, EntityEntry> entities = new LinkedHashMap<>();
        // 较新的先插入、较旧的后插入，与时间先后相反
        entities.put("article:2", new EntityEntry("article", "2", "新文章", JsonNodeFactory.instance.objectNode(), null, null, 200L, 1));
        entities.put("article:1", new EntityEntry("article", "1", "旧文章", JsonNodeFactory.instance.objectNode(), null, null, 100L, 1));
        Prior prior = new Prior(List.of(), entities);

        TurnScope turn = mock(TurnScope.class);
        when(turn.prior()).thenReturn(Optional.of(prior));
        when(turn.shared()).thenReturn(Map.of());
        when(turn.sessionShared()).thenReturn(Map.of());
        when(turn.platform()).thenReturn(Platform.empty());

        NodeScope scope = mock(NodeScope.class);
        when(scope.inputs()).thenReturn(Map.of());
        when(scope.outputs()).thenReturn(Map.of());

        GraphFrame frame = mock(GraphFrame.class);
        when(frame.turn()).thenReturn(turn);

        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        when(turn.graph()).thenReturn(graph);

        ToolExecutionContext ctx = new ToolExecutionContext(frame, node, scope);

        JsonNode tree = WorkingTree.of(ctx);
        JsonNode priorBag = tree.get("prior");

        assertThat(priorBag.get("article:2").get("displayName").asString()).isEqualTo("新文章");
        assertThat(priorBag.get("article:1").get("displayName").asString()).isEqualTo("旧文章");
        assertThat(priorBag.get("article").get("displayName").asString()).isEqualTo("新文章");
        assertThat(priorBag.get("article").get("id").asString()).isEqualTo("2");
    }
}
