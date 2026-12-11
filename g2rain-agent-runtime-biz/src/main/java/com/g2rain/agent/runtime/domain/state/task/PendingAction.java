package com.g2rain.agent.runtime.domain.state.task;


import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * 待确认的工具动作快照。
 * <p>
 * 典型场景：{@link CheckpointType#APPROVAL} 记下被拦下那次调用的 id、工具名与参数，用户
 * {@link ResumeAction#CONFIRM} 后再派发。
 * </p>
 * <p>该 record 本身不会执行工具，也不会因用户确认而自动改变状态。</p>
 *
 * @param callId   被写闸拦下那次调用的 id；确认派发与历史工具调用复用同一 id
 * @param toolName 待执行的工具名
 * @param args     工具参数 JSON 对象
 * @param notices  附加检查给出的警告说明，随确认内容展示给用户；没有为空列表
 * @author alpha
 * @since 2026/9/9
 */
public record PendingAction(String callId, String toolName, JsonNode args, List<String> notices) {

    public PendingAction {
        notices = List.copyOf(notices);
    }

    /**
     * 创建没有警告的待确认动作。
     *
     * @param callId   被拦下那次调用的 id
     * @param toolName 工具名
     * @param args     工具参数 JSON 对象
     */
    public PendingAction(String callId, String toolName, JsonNode args) {
        this(callId, toolName, args, List.of());
    }
}
