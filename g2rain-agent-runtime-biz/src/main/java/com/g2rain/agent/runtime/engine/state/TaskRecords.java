package com.g2rain.agent.runtime.engine.state;


import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 任务记录构造：任务结束时留在会话上的纪要，作为后续任务的前情。
 *
 * @author alpha
 * @since 2026/11/7
 */
final class TaskRecords {

    /**
     * 用户原文保留上限（字符）。
     */
    private static final int REQUEST_MAX_CHARS = 300;

    /**
     * 禁止实例化：只提供静态构造。
     */
    private TaskRecords() {

    }

    /**
     * 按任务元数据与本轮视图生成任务记录。
     *
     * @param task  已结束任务
     * @param scope 本轮视图
     * @return 任务记录
     */
    static TaskRecord of(TaskMetadata task, DefaultTurnScope scope) {
        return new TaskRecord(task.getTaskId(), task.getAgentId(), task.getGoalSummary(),
            task.getStatus(), task.getFinalMessage(), RuntimeUtils.clip(task.getRequest(), REQUEST_MAX_CHARS),
            task.getRejected(), task.getGoalMet(), entityKeys(task.getTaskId(), scope),
            attachments(task, scope), System.currentTimeMillis());
    }

    /**
     * 本任务涉及的实体键：实体上记的最近任务即为本任务。
     *
     * @param taskId 任务 id
     * @param scope  本轮视图
     * @return 实体键列表
     */
    private static List<String> entityKeys(String taskId, DefaultTurnScope scope) {
        return scope.entities().entrySet().stream()
            .filter(entry -> Objects.equals(taskId, entry.getValue().taskId()))
            .map(Map.Entry::getKey)
            .sorted()
            .toList();
    }

    /**
     * 本任务带 fileId 的附件：对话消息上的，加上本轮还没落成消息的回复附件，按 fileId 去重。
     *
     * <p>触发开启任务的用户消息登记时任务尚未创建，内存里没有任务 id，因此另按 {@code sourceMessageId} 认定；
     * 漏掉它，用户随这句话上传的文件就进不了任务记录，后续任务无法引用。</p>
     *
     * @param task  已结束任务
     * @param scope 本轮视图
     * @return 附件列表；没有时为空列表
     */
    private static List<Attachment> attachments(TaskMetadata task, DefaultTurnScope scope) {
        // 保序去重：先对话里出现的，再补本轮回复附件
        Map<Long, Attachment> byFileId = new LinkedHashMap<>();
        for (DialogueMessage message : scope.allDialogue()) {
            // 只收本任务的 USER / AGENT 发言
            if (!belongsTo(task, message)) {
                continue;
            }
            DialogueRole role = message.getRole();
            if (role != DialogueRole.USER && role != DialogueRole.AGENT) {
                continue;
            }
            collect(byFileId, message.getAttachments());
        }
        // 本轮生成结果可能还没 append 成最终回复
        collect(byFileId, scope.attachments());
        return List.copyOf(byFileId.values());
    }

    /**
     * 消息是否属于本任务：任务 id 一致，或就是触发开启任务的那条用户消息。
     *
     * @param task    任务
     * @param message 对话消息
     * @return 属于本任务时为 {@code true}
     */
    private static boolean belongsTo(TaskMetadata task, DialogueMessage message) {
        if (Objects.equals(task.getTaskId(), message.getTaskId())) {
            return true;
        }
        // 纯按钮动作开启的任务没有触发消息
        return Objects.nonNull(task.getSourceMessageId())
            && Objects.equals(task.getSourceMessageId(), message.getMessageId());
    }

    /**
     * 把带 fileId 的附件写入去重表。
     *
     * @param byFileId    按 fileId 去重的收集表
     * @param attachments 附件；可空
     */
    private static void collect(Map<Long, Attachment> byFileId, @Nullable List<Attachment> attachments) {
        if (Objects.isNull(attachments) || attachments.isEmpty()) {
            return;
        }
        for (Attachment attachment : attachments) {
            Long fileId = attachment.fileId();
            // 无 fileId 的（表格、生成中）不进任务记录
            if (Objects.isNull(fileId)) {
                continue;
            }
            byFileId.putIfAbsent(fileId, attachment);
        }
    }
}
