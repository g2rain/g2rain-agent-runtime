package com.g2rain.agent.runtime.engine.flow.graph;

import com.g2rain.agent.runtime.domain.execute.ExecutorResult;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.HaltReason;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.domain.state.task.RejectedAction;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.ArgSpec;
import com.g2rain.agent.runtime.spec.ToolSpec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultEffectHandler} 挂起、审批文案、清挂起与停图。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultEffectHandlerTest {

    private final RuntimeStateFacade stateFacade = mock(RuntimeStateFacade.class);
    private final DefaultEffectHandler handler = new DefaultEffectHandler(stateFacade);

    /**
     * 审批挂起：系统拼出「即将执行」+ 参数明细 + 警告，并写断点与焦点。
     */
    @Test
    void saveSuspend_rendersApprovalQuestion() {
        TaskNode node = node("n1", NodeStatus.SUSPENDED);
        node.setSkillKey("cms.write");
        TaskGraph graph = graph(node);

        ArgSpec title = new ArgSpec();
        title.setLabel("文章标题");
        ToolSpec tool = new ToolSpec();
        tool.setLabel("发布文章");
        tool.getArgs().put("title", title);
        SkillContract contract = new SkillContract();
        contract.getTools().put("publish", tool);
        Skill skill = new Skill("cms.write", null, contract);

        ObjectNode args = JsonNodeFactory.instance.objectNode().put("title", "G2rain 2.0");
        PendingAction pending = new PendingAction("call-1", "publish", args, List.of("注意去重"));
        GraphEffect.SaveSuspend save = new GraphEffect.SaveSuspend(
            "n1", HaltReason.APPROVAL, "发布新版官网文章", pending, null, null);

        TurnScope turn = mockTurn(graph, "n1");
        when(turn.entities()).thenReturn(new HashMap<>());
        when(stateFacade.evidenceOf(turn, "n1")).thenReturn(List.of());
        GraphFrame frame = new GraphFrame(turn, List.of(skill), null, null, null, null, null, null);

        handler.apply(frame, List.of(save));

        ArgumentCaptor<TaskCheckpoint> captor = ArgumentCaptor.forClass(TaskCheckpoint.class);
        verify(turn).suspend(captor.capture());
        verify(turn).focus("n1");
        String question = captor.getValue().getQuestion();
        assertThat(question).contains(RuntimeMessage.APPROVAL_ACTION.text("tool", "发布文章"));
        assertThat(question).contains("发布新版官网文章");
        assertThat(question).contains("文章标题：G2rain 2.0");
        assertThat(question).contains(RuntimeMessage.APPROVAL_NOTICE.text("message", "注意去重"));
    }

    /**
     * 清挂起：按帧上动作与本轮用户消息 id 调用 resume。
     */
    @Test
    void clearSuspend_resumesWithActionAndUserMessage() {
        TaskNode node = node("n1", NodeStatus.READY);
        TurnScope turn = mockTurn(graph(node), "n1");
        when(turn.userMessageId()).thenReturn("msg-1");
        GraphFrame frame = new GraphFrame(turn, List.of(), null, ResumeAction.CONFIRM, null, null, null, null);

        handler.apply(frame, List.of(new GraphEffect.ClearSuspend("n1")));

        verify(turn).resume(ResumeAction.CONFIRM, "msg-1");
    }

    /**
     * Halt 把回执挂到帧上。
     */
    @Test
    void halt_setsFrameResult() {
        TurnScope turn = mockTurn(graph(), null);
        GraphFrame frame = new GraphFrame(turn, List.of(), null, null, null, null, null, null);
        ExecutorResult result = new ExecutorResult(TaskStatus.SUCCEEDED, "n1");

        handler.apply(frame, List.of(new GraphEffect.Halt(result)));

        assertThat(frame.terminal()).isTrue();
        assertThat(frame.halt()).isEqualTo(result);
        verify(turn).setTaskStatus(TaskStatus.SUCCEEDED);
        verify(turn).focus("n1");
    }

    /**
     * MarkNode 交给 TurnScope.mark，由它写状态、错误码和终态时间。
     */
    @Test
    void markNode_delegatesToTurn() {
        TurnScope turn = mockTurn(graph(node("n1", NodeStatus.PENDING)), null);
        GraphFrame frame = new GraphFrame(turn, List.of(), null, null, null, null, null, null);

        handler.apply(frame, List.of(new GraphEffect.MarkNode("n1", NodeStatus.READY, "E", "失败")));

        verify(turn).mark("n1", NodeStatus.READY, "E", "失败");
    }

    /**
     * RecordRejection 交给 TurnScope.recordRejection。
     */
    @Test
    void recordRejection_delegatesToTurn() {
        TurnScope turn = mockTurn(graph(), null);
        GraphFrame frame = new GraphFrame(turn, List.of(), null, null, null, null, null, null);
        RejectedAction rejection = new RejectedAction("publish", JsonNodeFactory.instance.objectNode());

        handler.apply(frame, List.of(new GraphEffect.RecordRejection(rejection)));

        verify(turn).recordRejection(rejection);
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

    private static TurnScope mockTurn(TaskGraph graph, String focusNodeId) {
        TurnScope turn = mock(TurnScope.class);
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setCurrentNodeId(focusNodeId);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(graph);
        when(turn.checkpoint()).thenReturn(Optional.empty());
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "t1", 1L, "trace", 0L));
        return turn;
    }
}
