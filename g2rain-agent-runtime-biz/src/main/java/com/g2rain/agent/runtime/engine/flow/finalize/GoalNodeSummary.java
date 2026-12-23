package com.g2rain.agent.runtime.engine.flow.finalize;


import com.fasterxml.jackson.annotation.JsonInclude;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * 证据包里单个节点的事实。
 *
 * <p>节点状态为 DONE 且有 {@code target} 时，完成判定已保证目标写工具成功。</p>
 *
 * @param nodeId    节点 ID
 * @param title     节点标题；可空
 * @param objective 节点目标；可空
 * @param status    节点状态
 * @param target    完成目标（写工具注册名）；可空
 * @param claimed   完成目标是否由首个写调用自动记录（可能只是前置写操作）
 * @param writable  节点所用技能是否有写工具
 * @param delegated 是否为委派出的前置节点
 * @param result    节点结论；未完成为空
 * @param evidence  节点最近的成功调用摘要，用于核对结论是否有依据
 * @param tables    附带的数据表格概要，不含行数据
 * @author alpha
 * @since 2026/8/21
 */
public record GoalNodeSummary(String nodeId, @Nullable String title, @Nullable String objective, NodeStatus status,
                              @Nullable String target, boolean claimed, boolean writable, boolean delegated,
                              @Nullable String result, List<Call> evidence, List<TableBrief> tables) {

    public GoalNodeSummary {
        evidence = List.copyOf(evidence);
        tables = List.copyOf(tables);
    }

    /**
     * 一次成功调用的工具与结果。
     *
     * @param tool       工具注册名
     * @param result     结果内容；完整报文或摘要
     * @param truncated  只给出摘要时为 {@code true}；否则为 {@code null}，不输出
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Call(String tool, String result, @Nullable Boolean truncated) {

    }

    /**
     * 一张表的概要，不含行数据。
     *
     * @param title   标题；可空
     * @param total   真实行数
     * @param columns 列名
     */
    public record TableBrief(@Nullable String title, int total, List<String> columns) {

        public TableBrief {
            columns = List.copyOf(columns);
        }
    }
}
