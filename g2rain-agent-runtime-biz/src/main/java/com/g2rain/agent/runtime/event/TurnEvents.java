package com.g2rain.agent.runtime.event;

import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.TurnStatus;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.progress.StepView;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.spi.Attachment;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * {@link TurnEvent} 工厂：产出 PROGRESS、TITLE、RESULT 与续传 GONE 帧。
 *
 * @author alpha
 * @since 2026/8/27
 */
public final class TurnEvents {

    /**
     * 静态工厂，禁止实例化。
     */
    private TurnEvents() {

    }

    /**
     * 执行步骤帧。
     *
     * @param turn 本轮
     * @param step 步骤快照
     * @return PROGRESS 帧
     */
    public static TurnEvent progress(TurnScope turn, StepView step) {
        return new TurnEvent(TurnEventType.PROGRESS, turn.conversation().conversationId(), null, null,
            List.of(), List.of(), null, null, null, step, turn.traceId(), null, null, null);
    }

    /**
     * 会话标题帧。
     *
     * @param turn  本轮
     * @param title 会话标题
     * @return TITLE 帧
     */
    public static TurnEvent title(TurnScope turn, String title) {
        return new TurnEvent(TurnEventType.TITLE, turn.conversation().conversationId(), title, null,
            List.of(), List.of(), null, null, null, null, turn.traceId(), null, null, null);
    }

    /**
     * 本轮结果帧；只有 WAITING 才带动作与停顿原因，时间与耗时取自本轮最终回复。
     *
     * @param turn        本轮
     * @param status      本轮结果状态；空按 FAILED
     * @param text        回复正文
     * @param actions     可执行动作
     * @param suggestions 候选答案
     * @param errorCode   失败时的业务错误码；可空
     * @return RESULT 帧
     */
    public static TurnEvent result(TurnScope turn, @Nullable TurnStatus status, @Nullable String text,
                                   @Nullable List<ResumeAction> actions, @Nullable List<String> suggestions,
                                   @Nullable String errorCode) {
        TurnStatus outward = Objects.isNull(status) ? TurnStatus.FAILED : status;
        List<ResumeAction> allowed = outward == TurnStatus.WAITING ? copy(actions) : List.of();
        DialogueMessage reply = turn.reply().orElse(null);
        List<Attachment> attachments = resultAttachments(reply);
        return new TurnEvent(TurnEventType.RESULT, turn.conversation().conversationId(), text, outward,
            allowed, copy(suggestions),
            Objects.isNull(reply) ? null : reply.getCreatedAt(),
            Objects.isNull(reply) ? null : reply.getElapsedMs(),
            outward == TurnStatus.FAILED ? errorCode : null,
            null, turn.traceId(), haltReason(turn, outward), attachments, null);
    }

    /**
     * 本轮在编排外失败时的结果帧。
     *
     * @param traceId        本轮 ID
     * @param conversationId 会话 ID；新会话尚未生成时为空
     * @param text           对外文案
     * @param errorCode      业务错误码；链上没有业务异常时为空
     * @return RESULT 帧
     */
    public static TurnEvent failed(String traceId, @Nullable String conversationId, String text,
                                   @Nullable String errorCode) {
        return new TurnEvent(TurnEventType.RESULT, conversationId, text, TurnStatus.FAILED, List.of(), List.of(),
            null, null, errorCode, null, traceId, null, null, null);
    }

    /**
     * 续传无可跟随时的收口帧。
     *
     * @param conversationId 会话 ID；可空
     * @return GONE 帧
     */
    public static TurnEvent gone(@Nullable String conversationId) {
        return new TurnEvent(TurnEventType.GONE, conversationId, null, null, List.of(), List.of(),
            null, null, null, null, "", null, null, null);
    }

    /**
     * 最终回复上的附件；无回复或无附件时为空（不下发字段）。
     *
     * @param reply 最终回复；可空
     * @return 附件列表；无可下发内容时为 {@code null}
     */
    private static @Nullable List<Attachment> resultAttachments(@Nullable DialogueMessage reply) {
        if (Objects.isNull(reply)) {
            return null;
        }
        List<Attachment> attachments = reply.getAttachments();
        if (Objects.isNull(attachments) || attachments.isEmpty()) {
            return null;
        }
        return List.copyOf(attachments);
    }

    /**
     * WAITING 时从当前检查点取停顿原因名；其他状态不写。
     *
     * @param turn    本轮
     * @param outward 对外状态
     * @return 停顿原因名；非 WAITING 或无检查点为空
     */
    private static @Nullable String haltReason(TurnScope turn, TurnStatus outward) {
        if (outward != TurnStatus.WAITING) {
            return null;
        }
        TaskCheckpoint checkpoint = turn.checkpoint().orElse(null);
        if (Objects.isNull(checkpoint)) {
            return null;
        }

        return checkpoint.getHaltReason().name();
    }

    /**
     * 复制为不可变列表；空入参返回空列表。
     *
     * @param values 原列表；可空
     * @param <T>    元素类型
     * @return 不可变列表
     */
    private static <T> List<T> copy(@Nullable List<T> values) {
        return Objects.isNull(values) ? List.of() : List.copyOf(values);
    }
}
