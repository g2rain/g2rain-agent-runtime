package com.g2rain.agent.runtime.engine.tools.finish;


import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import org.jspecify.annotations.Nullable;

/**
 * 评估 finish 门槛时的只读入参。
 *
 * <p>节点与契约一律从 {@link #execution} 派生，避免与 ToolExecutionContext 双份传递。</p>
 *
 * @param output    拟写入的节点产出；可空
 * @param execution 工具执行上下文
 * @author alpha
 * @since 2026/8/21
 */
public record FinishContext(@Nullable Object output, ToolExecutionContext execution) {

    /**
     * 当前节点视图，取自执行上下文。
     *
     * @return 节点现场
     */
    public NodeScope node() {
        return execution.scope();
    }

    /**
     * 当前节点 ID，取自执行上下文。
     *
     * @return 节点 ID
     */
    public String nodeId() {
        return execution.getNodeId();
    }

    /**
     * 节点完成目标，取自执行上下文。
     *
     * @return 写工具注册名；没有完成目标时为 {@code null}
     */
    public @Nullable String target() {
        return execution.getTarget();
    }

    /**
     * 是否期望至少成功过一次业务工具。
     *
     * @return 执行上下文要求业务调用时为 {@code true}
     */
    public boolean expectsBusinessTools() {
        return execution.expectsBusinessTools();
    }

    /**
     * 当前技能契约，取自执行上下文。
     *
     * @return 技能契约；未装载时为 {@code null}
     */
    public @Nullable SkillContract contract() {
        return execution.contract();
    }
}
