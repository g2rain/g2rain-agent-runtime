package com.g2rain.agent.runtime.engine;


import com.g2rain.agent.runtime.domain.decision.AgentSelection;
import com.g2rain.agent.runtime.domain.decision.TurnMode;
import org.jspecify.annotations.Nullable;

/**
 * 本轮决策快照：处理模式，以及可选的 Agent 画像。
 * <p>是否续跑、建任务、带前情、沿用或新建计划、放弃上一脉络，都由 {@link TurnMode} 的方法给出。
 * 需要绑定 Agent 时使用 {@link #withAgent(AgentSelection)} 创建副本。</p>
 * <p>
 * 例：{@code new TurnDecision(TurnMode.CONTINUE_TASK, null)} → 续跑已有计划；
 * {@code new TurnDecision(TurnMode.START_WITH_CONTEXT, null).withAgent(selection)} → 带前情新开并绑定 Agent。
 * </p>
 *
 * @param mode  本轮模式
 * @param agent 本轮选定的 Agent 画像；未绑定时为 {@code null}
 * @author alpha
 * @since 2026/8/21
 */
public record TurnDecision(TurnMode mode, @Nullable AgentSelection agent) {

    /**
     * 在保持模式不变的前提下，附上或替换 Agent 画像。
     *
     * @param next 新的 Agent 画像；可为 {@code null} 表示清空
     * @return 带新 agent 字段的决策副本
     */
    public TurnDecision withAgent(@Nullable AgentSelection next) {
        // 模式原样保留，只换 Agent 画像
        return new TurnDecision(mode, next);
    }
}
