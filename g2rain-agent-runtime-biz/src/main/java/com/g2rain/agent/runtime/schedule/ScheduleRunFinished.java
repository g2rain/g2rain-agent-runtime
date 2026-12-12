package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.enums.NotifyChannel;
import com.g2rain.agent.runtime.enums.ScheduleRunStatus;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * 定时任务单次执行结束事件。
 *
 * @param organId        机构 ID
 * @param userId         创建者用户 ID
 * @param taskId         任务 ID
 * @param taskName       任务名称
 * @param runId          执行记录 ID
 * @param status         收口状态
 * @param conversationId 会话 ID；未跑到对话时可空
 * @param errorCode      失败错误码；可空
 * @param summary        本轮文案摘要；未执行到对话可空
 * @param channels       通知渠道；解析失败或为空时为 {@link List#of()}
 * @author alpha
 * @since 2026/12/12
 */
public record ScheduleRunFinished(Long organId, Long userId, Long taskId, String taskName, Long runId,
                                  ScheduleRunStatus status, @Nullable String conversationId, @Nullable String errorCode,
                                  @Nullable String summary, List<NotifyChannel> channels) {
}
