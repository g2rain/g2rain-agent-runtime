package com.g2rain.agent.runtime.domain.graph;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TaskGraph#delegate} 与 {@link TaskGraph#delegatedBefore} 验收。
 *
 * @author alpha
 * @since 2026/12/10
 */
class TaskGraphTest {

    /**
     * 委派应建子节点、委派边，并让父节点依赖子节点。
     */
    @Test
    void delegate_shouldCreateNodeEdgeAndParentDependency() {
        TaskGraph graph = new TaskGraph();
        TaskNode parent = node("parent", 2);
        graph.addNode(parent);

        TaskNode child = graph.delegate("parent", " skill.a ", "做标签");

        assertThat(child.getNodeId()).isNotBlank().isNotEqualTo("parent");
        assertThat(child.getSkillKey()).isEqualTo("skill.a");
        assertThat(child.getObjective()).isEqualTo("做标签");
        assertThat(child.getStatus()).isEqualTo(NodeStatus.READY);
        assertThat(child.getDelegateDepth()).isEqualTo(3);
        assertThat(child.getDependsOn()).isEmpty();
        assertThat(graph.getNodes()).containsExactly(parent, child);
        assertThat(parent.getDependsOn()).containsExactly(child.getNodeId());
        assertThat(graph.getEdges()).hasSize(1);
        TaskEdge edge = graph.getEdges().get(0);
        assertThat(edge.getFrom()).isEqualTo(child.getNodeId());
        assertThat(edge.getTo()).isEqualTo("parent");
        assertThat(edge.getType()).isEqualTo(EdgeType.DELEGATE);
    }

    /**
     * 失败、取消、跳过的同目标子节点算重复；完成不算。
     */
    @Test
    void delegatedBefore_shouldRecognizeFailedCancelledSkipped() {
        TaskGraph graph = new TaskGraph();
        TaskNode parent = node("parent", 0);
        graph.addNode(parent);
        TaskNode child = graph.delegate("parent", "skill.a", "目标");

        assertThat(graph.delegatedBefore("parent", "skill.a", "目标")).isFalse();

        child.setStatus(NodeStatus.DONE);
        assertThat(graph.delegatedBefore("parent", " skill.a ", "目标")).isFalse();

        child.setStatus(NodeStatus.FAILED);
        assertThat(graph.delegatedBefore("parent", "skill.a", "目标")).isTrue();
        child.setStatus(NodeStatus.CANCELLED);
        assertThat(graph.delegatedBefore("parent", "skill.a", "目标")).isTrue();
        child.setStatus(NodeStatus.SKIPPED);
        assertThat(graph.delegatedBefore("parent", "skill.a", "目标")).isTrue();

        assertThat(graph.delegatedBefore("parent", "skill.a", "另一个目标")).isFalse();
        assertThat(graph.delegatedBefore("parent", "skill.b", "目标")).isFalse();
    }

    /**
     * 并发委派应保留每一条子节点和委派边。
     */
    @Test
    void concurrentDelegate_shouldNotLoseEdges() throws Exception {
        TaskGraph graph = new TaskGraph();
        TaskNode parent = node("parent", 0);
        graph.addNode(parent);

        int times = 40;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<TaskNode>> futures = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                String skillKey = "skill-" + i;
                futures.add(pool.submit(() -> graph.delegate("parent", skillKey, "obj-" + skillKey)));
            }

            List<String> childIds = new ArrayList<>();
            for (Future<TaskNode> future : futures) {
                childIds.add(future.get(10, TimeUnit.SECONDS).getNodeId());
            }
            assertThat(childIds).doesNotHaveDuplicates().hasSize(times);
            assertThat(graph.getNodes()).hasSize(times + 1);
            assertThat(parent.getDependsOn()).containsExactlyInAnyOrderElementsOf(childIds);
            assertThat(graph.getEdges().stream().filter(TaskEdge::isDelegate).toList())
                .allSatisfy(edge -> assertThat(edge.getTo()).isEqualTo("parent"))
                .extracting(TaskEdge::getFrom)
                .containsExactlyInAnyOrderElementsOf(childIds);
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 建一个尚未入图的节点。
     *
     * @param id    节点 id
     * @param depth 委派层级
     * @return 节点
     */
    private static TaskNode node(String id, int depth) {
        TaskNode node = new TaskNode();
        node.setNodeId(id);
        node.setDelegateDepth(depth);
        return node;
    }
}
