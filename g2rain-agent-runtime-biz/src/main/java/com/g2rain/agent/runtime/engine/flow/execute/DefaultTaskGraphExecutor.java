package com.g2rain.agent.runtime.engine.flow.execute;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.execute.ExecutorResult;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.GraphStep;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.flow.graph.EffectHandler;
import com.g2rain.agent.runtime.engine.flow.graph.GraphEffect;
import com.g2rain.agent.runtime.engine.flow.graph.GraphKernel;
import com.g2rain.agent.runtime.engine.flow.graph.GraphTransitionReducer;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.model.nexus.vo.ModelCapabilityVo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 默认任务图执行器：在 {@link TurnScope} 上循环「取下一步 → 归约 → 应用副作用」直到停图。
 *
 * <p>节点态随 flush/persist 落盘，不整图 {@code saveGraph}。无 Task 时把上下文标 failed。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Component
@RequiredArgsConstructor
public class DefaultTaskGraphExecutor implements TaskGraphExecutor {

    /**
     * 根据当前帧决定本拍 GraphStep。
     */
    private final GraphKernel graphKernel;

    /**
     * 把副作用落到帧、断点与事件上。
     */
    private final EffectHandler effectHandler;

    /**
     * 把 GraphStep 归约成副作用列表，执行波时会进节点 / ReAct。
     */
    private final GraphTransitionReducer graphTransitionReducer;

    /**
     * 运行时配置：任务图调度步数上限。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 模型网关：本轮开始取一次模型容量。
     */
    private final ModelGateway modelGateway;

    /**
     * 执行任务图直至完成、挂起或失败，并把 {@link ExecutorResult} 写入上下文。
     *
     * @param context 本轮上下文（须已有会话与 Task）
     */
    @Override
    public void execute(TurnContext context) {
        TurnScope turn = context.getTurn();
        if (turn.task().isEmpty()) {
            Trace.at(TraceStage.GRAPH, "task_missing").error();
            context.setFailed(true);
            return;
        }

        // 每轮一次：与本轮 model 同放进 GraphFrame，各节点共用
        ModelCapabilityVo capability = modelGateway.capability(context.getRequest().getModel());
        GraphFrame frame = context.graphFrame(capability);
        int maxSteps = runtimeProperties.getPlan().getMaxGraphSteps();
        int steps = 0;
        while (!frame.terminal() && steps++ < maxSteps) {
            GraphKernel.Decision decision = graphKernel.next(frame);
            // 内核效果先落地，归约看到的已是回醒 / 就绪之后的图
            effectHandler.apply(frame, decision.effects());
            if (frame.terminal()) {
                break;
            }
            // 波外节点刚被标成 READY 时，本拍步骤是按旧状态选出的，下一拍再调度
            if (rescan(decision)) {
                continue;
            }
            List<GraphEffect> reduce = graphTransitionReducer.reduce(frame, decision.step());
            effectHandler.apply(frame, reduce);
        }

        // 调度来回打转时不能无限跑下去：超出步数上限按失败收口
        if (!frame.terminal()) {
            Trace.at(TraceStage.GRAPH, "step_limit").kv("maxSteps", maxSteps).error();
            effectHandler.apply(frame, List.of(new GraphEffect.Halt(new ExecutorResult(TaskStatus.FAILED))));
        }

        // 循环只在停图后退出，回执必然存在；任务状态与焦点由 Halt 效果写入
        ExecutorResult result = Objects.requireNonNull(frame.halt());
        context.setExecutorResult(result);
    }

    /**
     * 内核效果里有「不在本波里的节点升为 READY」时，本拍步骤已过时。
     *
     * <p>波内 PENDING 升 READY 已包含在 {@link GraphStep.ExecuteWave} 中，落地后直接执行。
     * 委派回醒的父节点当时还是等待委派，不在波里，需要再决定一次。</p>
     *
     * @param decision 本拍决定
     * @return 应跳过归约、进入下一拍时为 {@code true}
     */
    private static boolean rescan(GraphKernel.Decision decision) {
        List<GraphEffect> effects = decision.effects();
        if (effects.isEmpty()) {
            return false;
        }

        Set<String> inWave = decision.step() instanceof GraphStep.ExecuteWave(List<TaskNode> wave)
            ? wave.stream().map(TaskNode::getNodeId).collect(Collectors.toSet())
            : Set.of();
        return effects.stream().anyMatch(effect ->
            effect instanceof GraphEffect.MarkNode mark
                && mark.status() == NodeStatus.READY
                && !inWave.contains(mark.nodeId())
        );
    }
}
