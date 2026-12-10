package com.g2rain.agent.runtime.domain.entry;


import org.jspecify.annotations.Nullable;

/**
 * 描述入口拒绝响应所需的定位信息和展示文案。
 *
 * <p>该值对象不负责发送响应；调用方可用会话与任务标识关联日志，再把 {@code content}
 * 作为用户可见消息返回。任务尚未创建时 {@code taskId} 可以为空。
 * {@code failed} 区分提示（不算失败）与真正失败，避免管线靠本地化文案判断分支。</p>
 *
 * @param conversationId 会话 id
 * @param taskId         任务 id；可空
 * @param content        用户可见文案
 * @param failed         是否算失败；{@code false} 为提示（如无待处理事项）
 * @author alpha
 * @since 2026/12/10
 */
public record RejectedReply(String conversationId, @Nullable String taskId, String content, boolean failed) {

    /**
     * 提示性拒答：不算失败（如当前没有待确认的操作）。
     *
     * @param conversationId 会话 id
     * @param taskId         任务 id；可空
     * @param content        用户可见文案
     * @return {@code failed=false} 的拒答
     */
    public static RejectedReply notice(String conversationId, @Nullable String taskId, String content) {
        return new RejectedReply(conversationId, taskId, content, false);
    }

    /**
     * 失败性拒答：置失败并短路后续阶段。
     *
     * @param conversationId 会话 id
     * @param taskId         任务 id；可空
     * @param content        用户可见文案
     * @return {@code failed=true} 的拒答
     */
    public static RejectedReply failed(String conversationId, @Nullable String taskId, String content) {
        return new RejectedReply(conversationId, taskId, content, true);
    }
}
