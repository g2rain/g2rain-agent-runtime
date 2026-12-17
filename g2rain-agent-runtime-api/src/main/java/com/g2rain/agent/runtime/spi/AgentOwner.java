package com.g2rain.agent.runtime.spi;

/**
 * 本轮智能体的类型与所属机构，供动作语义与调用前检查带给本体服务。
 *
 * @param resourceType Studio 智能体资源类型（如 {@code PLATFORM}、{@code CUSTOM}）
 * @param organId      智能体所属机构 ID
 * @author alpha
 * @since 2026/12/17
 */
public record AgentOwner(String resourceType, Long organId) {

}
