package com.g2rain.agent.runtime.domain.state.task;


import com.g2rain.common.utils.Collections;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 任务前情：上一 Task 留给下一 Task 的可过期衔接包。
 *
 * <p>开新任务时生成，此后只读。含近期回合摘要、按指代匹配的会话记忆实体与证据引用，
 * 供 {@link com.g2rain.agent.runtime.domain.decision.TurnMode#START_WITH_CONTEXT} 继承；
 * 不参与当前任务图调度。</p>
 *
 * @param tasks     近期已结束任务的回合摘要
 * @param entities  按指代匹配的会话记忆实体
 * @param artifacts 产物引用（taskId + evidenceId）
 * @author alpha
 * @since 2026/10/3
 */
public record Prior(List<TaskRecord> tasks, Map<String, EntityEntry> entities, List<Map<String, String>> artifacts) {

    public Prior {
        tasks = List.copyOf(tasks);
        // 保序不可变副本，避免 Map.copyOf 丢掉插入顺序
        entities = Collections.orderedCopy(entities);
        artifacts = List.copyOf(artifacts);
    }

    /**
     * 按类型取最近提及的实体：键以 {@code type + ":"} 开头，取 {@code seenAt} 最大者；
     * 相同时按键比较，结果确定，不依赖迭代顺序。
     *
     * @param type 实体类型（如 {@code article}）
     * @return 该类型最近提及的实体条目；没有匹配时 empty
     */
    public Optional<Map.Entry<String, EntityEntry>> latest(String type) {
        String prefix = type + ":";
        return entities.entrySet().stream()
            .filter(entry -> entry.getKey().startsWith(prefix))
            .max(EntityEntry.LEAST_RECENT);
    }
}
