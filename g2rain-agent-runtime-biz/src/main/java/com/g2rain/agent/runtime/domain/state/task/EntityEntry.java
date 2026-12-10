package com.g2rain.agent.runtime.domain.state.task;


import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.Comparator;
import java.util.Map;

/**
 * 会话记忆中的一条实体索引（Hash field = {@link #key(String, String)}）。
 *
 * <p>保存已确认、可跨 Task 继承的结构化实体：类型、标识、展示名、属性、最近任务与来源证据。
 * persist 时由 {@link EntitySeed} 并入；任务前情按指代匹配读取，运行期不在此回写业务值。</p>
 *
 * @param type        实体类型
 * @param id          业务 id
 * @param displayName 展示名
 * @param attrs       属性 JSON
 * @param taskId      最近出现的任务；可空
 * @param evidenceId  来源证据；可空
 * @param seenAt      最近见到时间（毫秒）
 * @param mentions    出现次数
 * @author alpha
 * @since 2026/10/3
 */
public record EntityEntry(String type, String id, String displayName, JsonNode attrs, @Nullable String taskId,
                          @Nullable String evidenceId, long seenAt, int mentions) {

    /**
     * 实体索引键分隔符，键形如 {@code type:id}。
     */
    public static final String KEY_SEPARATOR = ":";

    /**
     * 拼实体索引键。
     *
     * @param type 实体类型
     * @param id   业务 id
     * @return {@code type} 与 {@code id} 用分隔符拼成的键
     */
    public static String key(String type, String id) {
        return type + KEY_SEPARATOR + id;
    }

    /**
     * 按最近提及从旧到新排序，同一时刻按键排序；淘汰取头部，截取最近提及的取 {@link Comparator#reversed()}。
     */
    public static final Comparator<Map.Entry<String, EntityEntry>> LEAST_RECENT =
        Comparator.<Map.Entry<String, EntityEntry>>comparingLong(entry -> entry.getValue().seenAt())
            .thenComparing(Map.Entry::getKey);
}
