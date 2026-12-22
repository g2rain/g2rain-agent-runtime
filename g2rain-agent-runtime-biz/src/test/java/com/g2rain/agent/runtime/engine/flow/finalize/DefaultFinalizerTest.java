package com.g2rain.agent.runtime.engine.flow.finalize;

import com.g2rain.agent.runtime.domain.decision.IntentResult;
import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.execute.ExecutorResult;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnStatus;
import com.g2rain.agent.runtime.domain.state.task.CheckpointType;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnDecision;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.TurnResult;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultFinalizer} 成功、挂起、失败兜底与取消。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultFinalizerTest {

    private GoalGate goalGate;
    private TableRenderer tableRenderer;
    private DefaultFinalizer finalizer;

    @BeforeEach
    void setUp() {
        goalGate = mock(GoalGate.class);
        when(goalGate.present(any(), any(), anyBoolean())).thenAnswer(inv -> inv.getArgument(1));
        tableRenderer = mock(TableRenderer.class);
        finalizer = new DefaultFinalizer(goalGate, tableRenderer);
    }

    /**
     * 图执行成功：回执 DONE，并关闭任务。
     */
    @Test
    void succeed_closesTaskAndReturnsDone() {
        TaskMetadata meta = meta(TaskStatus.RUNNING);
        DefaultTurnScope turn = turn(meta);
        TurnContext ctx = new TurnContext(request(), turn);
        ctx.setExecutorResult(new ExecutorResult(TaskStatus.SUCCEEDED));
        when(goalGate.present(any(), isNull(), eq(true))).thenReturn("已完成");

        TurnResult result = finalizer.finalize(ctx);

        assertThat(result.getStatus()).isEqualTo(TurnStatus.DONE);
        assertThat(result.getContent()).isEqualTo("已完成");
        assertThat(meta.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(turn.reply()).isPresent();
    }

    /**
     * 表格附件随答复一起写入。
     */
    @Test
    void succeed_replyCarriesTables() {
        DefaultTurnScope turn = turn(meta(TaskStatus.RUNNING));
        TurnContext ctx = new TurnContext(request(), turn);
        ctx.setExecutorResult(new ExecutorResult(TaskStatus.SUCCEEDED));
        when(goalGate.present(any(), isNull(), eq(true))).thenReturn("已完成");
        Attachment table = new Attachment(AttachmentType.TABLE, "示例", "{}");
        doAnswer(_ -> {
            turn.attach(table);
            return null;
        }).when(tableRenderer).attach(ctx);

        finalizer.finalize(ctx);

        assertThat(turn.reply().orElseThrow().getAttachments()).containsExactly(table);
    }

    /**
     * 挂起：正文取检查点问题，动作列表取自回执。
     */
    @Test
    void suspended_usesCheckpointQuestion() {
        TaskMetadata meta = meta(TaskStatus.SUSPENDED);
        TaskCheckpoint checkpoint = new TaskCheckpoint();
        checkpoint.setType(CheckpointType.FOLLOW_UP);
        checkpoint.setQuestion("请补充订单号");
        checkpoint.setAllowedActions(List.of(ResumeAction.REPLY, ResumeAction.CANCEL));
        DefaultTurnScope turn = turn(meta, checkpoint);
        TurnContext ctx = new TurnContext(request(), turn);
        ctx.setExecutorResult(new ExecutorResult(
            TaskStatus.SUSPENDED, "n1", "旧文案", CheckpointType.FOLLOW_UP,
            List.of(ResumeAction.REPLY, ResumeAction.CANCEL)));
        when(goalGate.present(any(), any(), eq(false))).thenReturn("旧文案");

        TurnResult result = finalizer.finalize(ctx);

        assertThat(result.getStatus()).isEqualTo(TurnStatus.WAITING);
        assertThat(result.getContent()).isEqualTo("请补充订单号");
        assertThat(result.getAllowedActions()).containsExactly(ResumeAction.REPLY, ResumeAction.CANCEL);
        assertThat(meta.getStatus()).isEqualTo(TaskStatus.SUSPENDED);
    }

    /**
     * 挂起期间只回复：正文保留本轮答复，动作列表仍取自检查点，任务保持挂起。
     */
    @Test
    void suspended_replyOnlyKeepsReply() {
        TaskMetadata meta = meta(TaskStatus.SUSPENDED);
        TaskCheckpoint checkpoint = new TaskCheckpoint();
        checkpoint.setType(CheckpointType.APPROVAL);
        checkpoint.setQuestion("请确认是否执行");
        checkpoint.setAllowedActions(List.of(ResumeAction.CONFIRM, ResumeAction.REJECT));
        TurnContext ctx = new TurnContext(request(), turn(meta, checkpoint));
        ctx.setDecision(new TurnDecision(TurnMode.REPLY_ONLY, null));
        IntentResult intent = new IntentResult();
        intent.setMode(TurnMode.REPLY_ONLY);
        intent.setUserReply("待确认的操作不能直接修改");
        ctx.setIntentResult(intent);

        TurnResult result = finalizer.finalize(ctx);

        assertThat(result.getStatus()).isEqualTo(TurnStatus.WAITING);
        assertThat(result.getContent()).isEqualTo("待确认的操作不能直接修改");
        assertThat(result.getAllowedActions()).containsExactly(ResumeAction.CONFIRM, ResumeAction.REJECT);
        assertThat(meta.getStatus()).isEqualTo(TaskStatus.SUSPENDED);
    }

    /**
     * 无回执时补失败兜底。
     */
    @Test
    void ensureResult_fillsFailedWhenMissing() {
        DefaultTurnScope turn = turn(null);
        TurnContext ctx = new TurnContext(request(), turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        when(goalGate.present(any(), any(), anyBoolean())).thenReturn(null);

        TurnResult result = finalizer.finalize(ctx);

        assertThat(result.getStatus()).isEqualTo(TurnStatus.FAILED);
        assertThat(result.getContent()).isEqualTo(RuntimeMessage.ERROR_GENERIC.text());
        assertThat(ctx.isFailed()).isTrue();
    }

    /**
     * 取消任务：不走 GoalGate 证据，直接取消文案。
     */
    @Test
    void cancelTask_returnsCancelled() {
        TaskMetadata meta = meta(TaskStatus.RUNNING);
        DefaultTurnScope turn = turn(meta);
        TurnContext ctx = new TurnContext(request(), turn);
        ctx.setDecision(new TurnDecision(TurnMode.CANCEL_TASK, null));

        TurnResult result = finalizer.finalize(ctx);

        assertThat(result.getStatus()).isEqualTo(TurnStatus.CANCELLED);
        assertThat(result.getContent()).isEqualTo(RuntimeMessage.REPLY_CANCELLED.text());
        verify(goalGate, never()).present(any(), any(), anyBoolean());
        assertThat(meta.getStatus()).isEqualTo(TaskStatus.CANCELLED);
    }

    private static TaskMetadata meta(TaskStatus status) {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setStatus(status);
        return meta;
    }

    private static DefaultTurnScope turn(TaskMetadata meta) {
        return turn(meta, null);
    }

    private static DefaultTurnScope turn(TaskMetadata meta, TaskCheckpoint checkpoint) {
        ConversationFence fence = new ConversationFence("c1", "u1",
            meta == null ? null : meta.getTaskId(), 1L, "trace", 1L);
        return TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            meta, new TaskGraph(), checkpoint, new HashMap<>(), null, new HashMap<>(), 60);
    }

    private static TurnRequest request() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        return request;
    }
}
