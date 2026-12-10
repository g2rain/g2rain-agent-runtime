package com.g2rain.agent.runtime.engine.flow.plan;

import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.plan.PlanStep;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PlanGraphs} 依赖校验、环检测与落图。
 *
 * @author alpha
 * @since 2026/12/10
 */
class PlanGraphsTest {

    /**
     * 有环的步骤列表校验失败。
     */
    @Test
    void valid_rejectsCycle() {
        List<PlanStep> cyclic = List.of(
            step("a", List.of("b")),
            step("b", List.of("a"))
        );

        assertThat(PlanGraphs.valid(cyclic)).isFalse();
    }

    /**
     * 自环或依赖指向不存在的步骤时校验失败。
     */
    @Test
    void valid_rejectsSelfAndMissingDepends() {
        assertThat(PlanGraphs.valid(List.of(step("a", List.of("a"))))).isFalse();
        assertThat(PlanGraphs.valid(List.of(step("a", List.of("missing"))))).isFalse();
    }

    /**
     * 无环合法步骤可落图，并找出首个 READY 节点。
     */
    @Test
    void materialize_andFirstReady() {
        List<PlanStep> steps = List.of(
            step("s1", List.of()),
            step("s2", List.of("s1"))
        );
        assertThat(PlanGraphs.valid(steps)).isTrue();

        TaskGraph graph = PlanGraphs.materialize(steps);
        assertThat(graph.getNodes()).hasSize(2);
        assertThat(graph.getEdges()).hasSize(1);
        assertThat(graph.getNodes().getFirst().getStatus()).isEqualTo(NodeStatus.READY);
        assertThat(graph.getNodes().get(1).getStatus()).isEqualTo(NodeStatus.PENDING);
        assertThat(PlanGraphs.firstReadyNodeId(graph)).isEqualTo(graph.getNodes().getFirst().getNodeId());
    }

    private static PlanStep step(String id, List<String> dependsOn) {
        return new PlanStep(id, id, "do " + id, "skill." + id, dependsOn, null);
    }
}
