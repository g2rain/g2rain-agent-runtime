package com.g2rain.agent.runtime.domain.state.dialogue;

import com.g2rain.agent.runtime.domain.entry.EntryResult;
import com.g2rain.agent.runtime.domain.entry.RejectedReply;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.TurnStatus;
import com.g2rain.agent.runtime.engine.DefaultTurnPipeline;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.TurnResult;
import com.g2rain.agent.runtime.engine.flow.decision.TurnDispatcher;
import com.g2rain.agent.runtime.engine.flow.entry.TurnEntryGuard;
import com.g2rain.agent.runtime.engine.flow.execute.TaskGraphExecutor;
import com.g2rain.agent.runtime.engine.flow.finalize.DefaultFinalizer;
import com.g2rain.agent.runtime.engine.flow.finalize.Finalizer;
import com.g2rain.agent.runtime.engine.flow.finalize.GoalGate;
import com.g2rain.agent.runtime.engine.flow.finalize.TableRenderer;
import com.g2rain.agent.runtime.engine.flow.hydrate.Hydrator;
import com.g2rain.agent.runtime.engine.flow.lifecycle.TaskLifecycle;
import com.g2rain.agent.runtime.engine.flow.plan.Planner;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 四处智能体回复路径：角色、类型、{@code messageId}、{@code traceId}。
 *
 * @author alpha
 * @since 2026/12/10
 */
class AgentReplyMessageTest {

    /**
     * ReAct 节点回复：与 {@code DefaultReActLoop.appendNodeReply} 同形组装（含 messageId）。
     */
    @Test
    void reactNodeReply_hasRoleTypeMessageIdTraceId() {
        DialogueMessage message = DialogueMessage.agentReply("节点中间文字", "trace-react");
        message.setNodeId("n1");
        message.setTaskId("t1");
        message.setRound(2);

        assertAgentReply(message, "节点中间文字", "trace-react");
        assertThat(message.getNodeId()).isEqualTo("n1");
        assertThat(message.getRound()).isEqualTo(2);
    }

    /**
     * 收尾回复：经 {@link DefaultFinalizer} 追加。
     */
    @Test
    void finalizerReply_hasRoleTypeMessageIdTraceId() {
        DefaultTurnScope turn = turn("trace-final");
        GoalGate goalGate = mock(GoalGate.class);
        when(goalGate.present(any(), any(), anyBoolean())).thenReturn("收尾正文");
        DefaultFinalizer finalizer = new DefaultFinalizer(goalGate, mock(TableRenderer.class));

        finalizer.finalize(new TurnContext(request(), turn));

        DialogueMessage reply = turn.reply().orElseThrow();
        assertAgentReply(reply, "收尾正文", "trace-final");
    }

    /**
     * 本轮失败回复：经 {@link DefaultTurnScope#fail} 追加。
     */
    @Test
    void turnFailReply_hasRoleTypeMessageIdTraceId() {
        DefaultTurnScope turn = turn("trace-fail");

        turn.fail("本轮失败说明", "E_FAIL");

        DialogueMessage reply = turn.reply().orElseThrow();
        assertAgentReply(reply, "本轮失败说明", "trace-fail");
    }

    /**
     * 闸门拒答回复：经 {@link DefaultTurnPipeline} 入口拒答追加。
     */
    @Test
    void gateRejectReply_hasRoleTypeMessageIdTraceId() {
        TurnEntryGuard entryGuard = mock(TurnEntryGuard.class);
        when(entryGuard.guard(any())).thenReturn(EntryResult.reject(
            RejectedReply.failed("c1", "t1", RuntimeMessage.ACTION_MISSING.text())));

        DefaultTurnPipeline pipeline = new DefaultTurnPipeline(
            entryGuard,
            mock(TurnDispatcher.class),
            mock(TaskLifecycle.class),
            mock(Hydrator.class),
            mock(Planner.class),
            mock(TaskGraphExecutor.class),
            mock(Finalizer.class),
            mock(StepEvents.class),
            mock(com.g2rain.agent.runtime.engine.media.TurnMediaSupport.class)
        );

        TurnScope turn = mock(TurnScope.class);
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "t1", 1L, "trace-gate", 0L));
        when(turn.traceId()).thenReturn("trace-gate");

        TurnResult result = pipeline.run(new TurnContext(request(), turn));
        assertThat(result.getStatus()).isEqualTo(TurnStatus.FAILED);

        ArgumentCaptor<DialogueMessage> captor = ArgumentCaptor.forClass(DialogueMessage.class);
        verify(turn).append(captor.capture());
        assertAgentReply(captor.getValue(), RuntimeMessage.ACTION_MISSING.text(), "trace-gate");
    }

    private static void assertAgentReply(DialogueMessage message, String content, String traceId) {
        assertThat(message.getRole()).isEqualTo(DialogueRole.AGENT);
        assertThat(message.getType()).isEqualTo(MessageType.AGENT_REPLY);
        assertThat(message.getMessageId()).isNotBlank();
        assertThat(message.getTraceId()).isEqualTo(traceId);
        assertThat(message.getText()).isEqualTo(content);
    }

    private static DefaultTurnScope turn(String traceId) {
        ConversationFence fence = new ConversationFence("c1", "u1", "t1", 1L, traceId, 1L);
        return TurnScopes.create(1L, 1L, traceId, fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
    }

    private static TurnRequest request() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        return request;
    }
}
