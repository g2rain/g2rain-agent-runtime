package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.spec.SourceType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DefaultTurnScope} 生命周期：start / close / abort。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultTurnScopeLifecycleTest {

    @Test
    void start_withoutActiveTask_switchesFence() {
        DefaultTurnScope turn = turn(null, new TaskGraph());
        TaskMetadata next = task("t2");
        Prior prior = new Prior(List.of(), Map.of());

        turn.start(next, prior);

        assertThat(turn.task()).contains(next);
        assertThat(turn.conversation().activeTaskId()).isEqualTo("t2");
        assertThat(turn.prior()).contains(prior);
        assertThat(turn.closedTasks()).isEmpty();
    }

    @Test
    void start_withActiveTask_snapshotsAndResets() {
        TaskMetadata old = task("t1");
        TaskNode node = graphNode("n1", NodeStatus.RUNNING);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        DefaultTurnScope turn = turn(old, graph);
        turn.share("k", new Sourced<>("v", new Source(SourceType.EVIDENCE, "e", "p"), false));
        DefaultNodeScope scope = new DefaultNodeScope(turn, "n1", Map.of(), Map.of(), Map.of(),
            new ArrayList<>(), new ArrayList<>(), 1, 10L);
        turn.attach(scope);

        TaskMetadata next = task("t2");
        turn.start(next, new Prior(List.of(), Map.of()));

        assertThat(turn.closedTasks()).hasSize(1);
        assertThat(turn.closedTasks().getFirst().metadata().getTaskId()).isEqualTo("t1");
        assertThat(turn.closedTasks().getFirst().spaces()).containsKey("n1");
        assertThat(turn.task()).contains(next);
        assertThat(turn.shared()).isEmpty();
        assertThat(turn.nodes()).isEmpty();
        assertThat(turn.graph().getNodes()).isEmpty();
        assertThat(turn.conversation().activeTaskId()).isEqualTo("t2");
    }

    @Test
    void close_setsTerminalAndSettlesOpenNodes() {
        TaskMetadata meta = task("t1");
        TaskNode pending = graphNode("p1", NodeStatus.PENDING);
        TaskNode ready = graphNode("r1", NodeStatus.READY);
        TaskNode running = graphNode("run", NodeStatus.RUNNING);
        TaskNode done = graphNode("d1", NodeStatus.DONE);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(pending, ready, running, done));
        DefaultTurnScope turn = turn(meta, graph);

        turn.close(TaskStatus.SUCCEEDED, "完成");

        assertThat(meta.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(meta.getFinalMessage()).isEqualTo("完成");
        assertThat(pending.getStatus()).isEqualTo(NodeStatus.SKIPPED);
        assertThat(ready.getStatus()).isEqualTo(NodeStatus.SKIPPED);
        assertThat(running.getStatus()).isEqualTo(NodeStatus.CANCELLED);
        assertThat(done.getStatus()).isEqualTo(NodeStatus.DONE);
        assertThat(turn.conversation().activeTaskId()).isEqualTo("t1");
    }

    @Test
    void close_withoutTask_noop() {
        DefaultTurnScope turn = turn(null, new TaskGraph());
        turn.close(TaskStatus.SUCCEEDED, "x");
        assertThat(turn.task()).isEmpty();
    }

    @Test
    void abort_failsCurrentAndRunningThenCloses() {
        TaskMetadata meta = task("t1");
        meta.setCurrentNodeId("cur");
        TaskNode current = graphNode("cur", NodeStatus.RUNNING);
        TaskNode otherRunning = graphNode("run2", NodeStatus.RUNNING);
        TaskNode pending = graphNode("p1", NodeStatus.PENDING);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(current, otherRunning, pending));
        DefaultTurnScope turn = turn(meta, graph);

        turn.abort("中止", "E_ABORT");

        assertThat(current.getStatus()).isEqualTo(NodeStatus.FAILED);
        assertThat(current.getErrorCode()).isEqualTo("E_ABORT");
        assertThat(current.getErrorMessage()).isEqualTo("中止");
        assertThat(otherRunning.getStatus()).isEqualTo(NodeStatus.FAILED);
        assertThat(pending.getStatus()).isEqualTo(NodeStatus.SKIPPED);
        assertThat(meta.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(meta.getFinalMessage()).isEqualTo("中止");
    }

    private static DefaultTurnScope turn(TaskMetadata task, TaskGraph graph) {
        ConversationFence fence = new ConversationFence("c1", "u1",
            task == null ? null : task.getTaskId(), 1L, "trace", System.currentTimeMillis());
        return TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            task, graph, null, new HashMap<>(), null, new HashMap<>(), 60);
    }

    private static TaskMetadata task(String taskId) {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId(taskId);
        meta.setConversationId("c1");
        meta.setStatus(TaskStatus.RUNNING);
        return meta;
    }

    private static TaskNode graphNode(String id, NodeStatus status) {
        TaskNode node = new TaskNode();
        node.setNodeId(id);
        node.setStatus(status);
        return node;
    }
}
