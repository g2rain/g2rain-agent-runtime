package com.g2rain.agent.runtime.engine.tools.builtin;


import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.HaltReason;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;

import java.util.List;
import java.util.Objects;

/**
 * 判定节点为什么停下等用户，并约束停顿期间可用的控流动作。
 *
 * <p>追问的原因按以下顺序判定，模型不能自行声明，也不再校验追问依据：
 * <ol>
 *   <li>有前置条件拒绝待用户决定 → {@link HaltReason#DENIED}，不校验待补参数；</li>
 *   <li>最近一次业务调用返回多条候选 → {@link HaltReason#AMBIGUOUS}；</li>
 *   <li>带待补参数 → {@link HaltReason#MISSING_INPUT}；</li>
 *   <li>其余 → {@link HaltReason#UNRESOLVED}。</li>
 * </ol>
 * 追问得到的值仍只能用于契约允许来自用户的参数，该校验在参数绑定处执行。</p>
 *
 * <p>停顿期间的约束：有补查待完成时不能追问、失败或完成；有拒绝待用户决定时不能失败。</p>
 *
 * @author alpha
 * @since 2026/11/21
 */
final class HaltResolver {

    private HaltResolver() {

    }

    /**
     * 判定追问的停顿原因；只按停顿场景归类，不再因缺少依据而拒绝。
     *
     * @param ctx            节点执行现场
     * @param expectedFields 模型给出的待补参数名
     * @return 停顿原因
     */
    static HaltReason followUp(ToolExecutionContext ctx, List<String> expectedFields) {
        // 有拒绝待用户决定时优先：不校验也不保存待补参数
        if (Objects.nonNull(ctx.scope().note(NodeNote.GUARD_DENIAL))) {
            return HaltReason.DENIED;
        }

        // 最近一次业务调用返回多条候选：请用户选择
        if (lastCallAmbiguous(ctx)) {
            return HaltReason.AMBIGUOUS;
        }

        // 带了待补参数：缺参追问
        if (!expectedFields.isEmpty()) {
            return HaltReason.MISSING_INPUT;
        }

        // 其余：需要用户补充说明或澄清，不带待补参数
        return HaltReason.UNRESOLVED;
    }

    /**
     * 有补查待完成时拒绝：须先按补查提示查询，再重新调用被拦下的工具。
     *
     * @param ctx 节点执行现场
     */
    static void requireNoLookup(ToolExecutionContext ctx) {
        String tool = ctx.scope().note(NodeNote.GUARD_LOOKUP);
        if (Objects.nonNull(tool)) {
            throw new ToolRejectedException(RuntimeErrorCode.LOOKUP_PENDING,
                ModelHint.NEXT_LOOKUP.text("tool", tool), tool);
        }
    }

    /**
     * 有拒绝待用户决定时拒绝：须追问用户，由用户决定如何处理。
     *
     * @param ctx 节点执行现场
     */
    static void requireNoDecision(ToolExecutionContext ctx) {
        String tool = ctx.scope().note(NodeNote.GUARD_DENIAL);
        if (Objects.nonNull(tool)) {
            throw new ToolRejectedException(RuntimeErrorCode.DECISION_PENDING, ModelHint.NEXT_DECISION.text(), tool);
        }
    }

    /**
     * 本节点最近一次业务调用成功且有抽取项返回多条，需要用户从候选中选择。
     *
     * @param ctx 节点执行现场
     * @return 有多条候选
     */
    private static boolean lastCallAmbiguous(ToolExecutionContext ctx) {
        List<EvidenceHead> evidence = ctx.scope().evidence();
        if (evidence.isEmpty()) {
            return false;
        }

        EvidenceHead last = evidence.getLast();
        return last.done() && Objects.nonNull(last.extractCounts())
            && last.extractCounts().values().stream().anyMatch(count -> count > 1);
    }
}
