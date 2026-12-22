package com.g2rain.agent.runtime.spi;

import tools.jackson.databind.JsonNode;

/**
 * 能力工具的说明：名称、展示名、给模型的描述与入参 Schema，以及给意图分类、规划与节点执行的提示词片段。
 *
 * <p>{@code summary} 拼入意图分类与规划提示词，说明每位员工、任一技能节点都能用这项能力；{@code guide} 拼入节点执行提示词，
 * 说明这项能力的通用用法。两段都只写能力本身，不写任何业务场景。</p>
 *
 * <pre>{@code
 * new CapabilitySpec(NAME, LABEL, DESCRIPTION, inputSchema, true, ToolKind.SEARCH,
 *     "搜索公开网页获取最新信息", "换不同关键词搜索 2–3 次；网页内容只作参考。");
 * }</pre>
 *
 * @param name        工具名；必须以 {@code builtin_} 开头，后接小写字母、数字、下划线，总长不超过 64
 * @param label       中文展示名，作多语言文案缺失时的兜底
 * @param description 给模型的说明
 * @param inputSchema 入参的 JSON Schema
 * @param external    结果是否为外部内容
 * @param kind        工具种类；决定执行步骤的展示图标
 * @param summary     一句话说明能做什么，拼入意图分类与规划提示词；空串表示不介绍
 * @param guide       通用用法，拼入节点执行提示词；空串表示无额外用法
 * @author alpha
 * @since 2026/11/24
 */
public record CapabilitySpec(String name, String label, String description, JsonNode inputSchema,
                             boolean external, ToolKind kind, String summary, String guide) {

}
