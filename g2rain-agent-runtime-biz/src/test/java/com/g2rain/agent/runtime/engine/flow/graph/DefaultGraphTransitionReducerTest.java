package com.g2rain.agent.runtime.engine.flow.graph;

import com.g2rain.agent.runtime.domain.execute.ExecutorResult;
import com.g2rain.agent.runtime.domain.graph.EdgeType;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.GraphStep;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskEdge;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.CheckpointType;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.ToolSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultGraphTransitionReducer} 挂起、拒绝、空闲收口与执行波。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultGraphTransitionReducerTest {

    private NodeRunner nodeRunner;
    private DefaultGraphTransitionReducer reducer;

    @BeforeEach
    void setUp() {
        nodeRunner = mock(NodeRunner.class);
        reducer = new DefaultGraphTransitionReducer(nodeRunner, new DefaultNodeStateMachine());
    }

    /**
     * 唤醒焦点：不改状态，产出 MarkNode(READY) 与 ClearSuspend。
     */
    @Test
    void wakeFocus_readySuspendedAndClearSuspend() {
        TaskNode node = node("n1", NodeStatus.SUSPENDED);
        TaskGraph graph = graph(node);
        GraphFrame frame = frame(graph, node, ResumeAction.CONFIRM, null, List.of(), meta("t1", "n1"));

        List<GraphEffect> effects = reducer.reduce(frame, new GraphStep.WakeFocus());

        assertThat(node.getStatus()).isEqualTo(NodeStatus.SUSPENDED);
        assertThat(effects).containsExactly(
            GraphEffect.MarkNode.of("n1", NodeStatus.READY),
            new GraphEffect.ClearSuspend("n1"));
    }

    /**
     * 用户拒绝审批：节点 CANCELLED、记下拒绝动作、停图 CANCELLED。
     */
    @Test
    void closeByAction_rejectRecordsRejectionAndHaltsCancelled() {
        TaskNode node = node("n1", NodeStatus.SUSPENDED);
        node.setSkillKey("cms.write");
        TaskGraph graph = graph(node);

        ObjectNode args = JsonNodeFactory.instance.objectNode().put("title", "hello");
        PendingAction pending = new PendingAction("call-1", "publish", args);
        TaskCheckpoint checkpoint = approvalCheckpoint("n1", pending);

        ToolSpec tool = new ToolSpec();
        tool.setLabel("发布文章");
        SkillContract contract = new SkillContract();
        contract.getTools().put("publish", tool);
        Skill skill = new Skill("cms.write", null, contract);

        TaskMetadata task = meta("t1", "n1");
        GraphFrame frame = frame(graph, node, ResumeAction.REJECT, checkpoint, List.of(skill), task);

        List<GraphEffect> effects = reducer.reduce(frame, new GraphStep.CloseByAction());

        assertThat(task.getRejected()).isNull();
        assertThat(node.getStatus()).isEqualTo(NodeStatus.SUSPENDED);
        assertThat(effects).contains(
            GraphEffect.MarkNode.of("n1", NodeStatus.CANCELLED),
            new GraphEffect.ClearSuspend("n1"));
        GraphEffect.RecordRejection recorded = effects.stream()
            .filter(GraphEffect.RecordRejection.class::isInstance)
            .map(GraphEffect.RecordRejection.class::cast)
            .findFirst()
            .orElseThrow();
        assertThat(recorded.rejection().toolName()).isEqualTo("publish");
        GraphEffect.Halt halt = effects.stream()
            .filter(GraphEffect.Halt.class::isInstance)
            .map(GraphEffect.Halt.class::cast)
            .findFirst()
            .orElseThrow();
        assertThat(halt.result().status()).isEqualTo(TaskStatus.CANCELLED);
        assertThat(halt.result().message()).contains(RuntimeMessage.REPLY_REJECTED.text("action", "发布文章"));
    }

    /**
     * 用户取消：节点 CANCELLED，通用取消文案，不停记拒绝动作。
     */
    @Test
    void closeByAction_cancelHaltsWithoutRejection() {
        TaskNode node = node("n1", NodeStatus.SUSPENDED);
        TaskGraph graph = graph(node);
        GraphFrame frame = frame(graph, node, ResumeAction.CANCEL, null, List.of(), meta("t1", "n1"));

        List<GraphEffect> effects = reducer.reduce(frame, new GraphStep.CloseByAction());

        assertThat(effects).contains(
            GraphEffect.MarkNode.of("n1", NodeStatus.CANCELLED),
            new GraphEffect.ClearSuspend("n1"));
        assertThat(effects).noneMatch(GraphEffect.RecordRejection.class::isInstance);
        GraphEffect.Halt halt = effects.stream()
            .filter(GraphEffect.Halt.class::isInstance)
            .map(GraphEffect.Halt.class::cast)
            .findFirst()
            .orElseThrow();
        assertThat(halt.result().status()).isEqualTo(TaskStatus.CANCELLED);
        assertThat(halt.result().message()).isNull();
    }

    /**
     * 全图 DONE → 成功停图。
     */
    @Test
    void resolveIdle_allDone_succeeds() {
        TaskNode done = node("n1", NodeStatus.DONE);
        GraphFrame frame = frame(graph(done), done, null, null, List.of(), meta("t1", "n1"));

        List<GraphEffect> effects = reducer.reduce(frame, new GraphStep.ResolveIdle());

        assertThat(effects).containsExactly(new GraphEffect.Halt(new ExecutorResult(TaskStatus.SUCCEEDED)));
    }

    /**
     * 节点 FAILED（非委派子）→ 任务失败。
     */
    @Test
    void resolveIdle_failedNode_haltsFailed() {
        TaskNode failed = node("n1", NodeStatus.FAILED);
        GraphFrame frame = frame(graph(failed), failed, null, null, List.of(), meta("t1", "n1"));

        GraphEffect.Halt halt = (GraphEffect.Halt) reducer.reduce(frame, new GraphStep.ResolveIdle()).getFirst();
        assertThat(halt.result().status()).isEqualTo(TaskStatus.FAILED);
        assertThat(halt.result().currentNodeId()).isEqualTo("n1");
    }

    /**
     * 委派子节点失败不拖垮整图：父已 DONE 时仍成功。
     */
    @Test
    void resolveIdle_delegateChildFailed_ignoredForTask() {
        TaskNode parent = node("parent", NodeStatus.DONE);
        TaskNode child = node("child", NodeStatus.FAILED);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(parent, child));
        graph.setEdges(List.of(new TaskEdge("child", "parent", EdgeType.DELEGATE)));
        GraphFrame frame = frame(graph, parent, null, null, List.of(), meta("t1", "parent"));

        GraphEffect.Halt halt = (GraphEffect.Halt) reducer.reduce(frame, new GraphStep.ResolveIdle()).getFirst();
        assertThat(halt.result().status()).isEqualTo(TaskStatus.SUCCEEDED);
    }

    /**
     * 图上仍有挂起节点 → 挂起回执。
     */
    @Test
    void resolveIdle_suspended_haltsSuspended() {
        TaskNode suspended = node("n1", NodeStatus.SUSPENDED);
        TaskCheckpoint checkpoint = new TaskCheckpoint();
        checkpoint.setType(CheckpointType.FOLLOW_UP);
        checkpoint.setHaltReason(com.g2rain.agent.runtime.domain.state.task.HaltReason.MISSING_INPUT);
        checkpoint.setQuestion("请补充订单号");
        checkpoint.setAllowedActions(List.of(ResumeAction.REPLY, ResumeAction.CANCEL));
        GraphFrame frame = frame(graph(suspended), suspended, null, checkpoint, List.of(), meta("t1", "n1"));

        GraphEffect.Halt halt = (GraphEffect.Halt) reducer.reduce(frame, new GraphStep.ResolveIdle()).getFirst();
        assertThat(halt.result().status()).isEqualTo(TaskStatus.SUSPENDED);
        assertThat(halt.result().message()).isEqualTo("请补充订单号");
        assertThat(halt.result().checkpointType()).isEqualTo(CheckpointType.FOLLOW_UP);
    }

    /**
     * 执行波只跑首个节点，副作用原样返回。
     */
    @Test
    void executeWave_runsFirstNode() {
        TaskNode ready = node("n1", NodeStatus.READY);
        GraphFrame frame = frame(graph(ready), ready, null, null, List.of(), meta("t1", "n1"));
        List<GraphEffect> produced = List.of(new GraphEffect.Halt(new ExecutorResult(TaskStatus.SUCCEEDED)));
        when(nodeRunner.run(any(), any())).thenReturn(produced);

        List<GraphEffect> effects = reducer.reduce(frame, new GraphStep.ExecuteWave(List.of(ready)));

        verify(nodeRunner).run(eq(ready), eq(frame));
        assertThat(effects).isEqualTo(produced);
    }

    private static TaskNode node(String id, NodeStatus status) {
        TaskNode node = new TaskNode();
        node.setNodeId(id);
        node.setStatus(status);
        return node;
    }

    private static TaskGraph graph(TaskNode... nodes) {
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(nodes));
        graph.setEdges(List.of());
        return graph;
    }

    private static TaskMetadata meta(String taskId, String nodeId) {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId(taskId);
        meta.setCurrentNodeId(nodeId);
        return meta;
    }

    private static TaskCheckpoint approvalCheckpoint(String nodeId, PendingAction pending) {
        TaskCheckpoint checkpoint = new TaskCheckpoint();
        checkpoint.setNodeId(nodeId);
        checkpoint.setType(CheckpointType.APPROVAL);
        checkpoint.setHaltReason(com.g2rain.agent.runtime.domain.state.task.HaltReason.APPROVAL);
        checkpoint.setPendingAction(pending);
        checkpoint.setAllowedActions(List.of(ResumeAction.CONFIRM, ResumeAction.REJECT, ResumeAction.CANCEL));
        return checkpoint;
    }

    private static GraphFrame frame(TaskGraph graph, TaskNode focus, ResumeAction action,
                                    TaskCheckpoint checkpoint, List<Skill> skills, TaskMetadata meta) {
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(graph);
        when(turn.checkpoint()).thenReturn(Optional.ofNullable(checkpoint));
        when(turn.resumed()).thenReturn(Optional.empty());
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "t1", 1L, "trace", 0L));
        return new GraphFrame(turn, skills, null, action, null, null, null, null);
    }
}
