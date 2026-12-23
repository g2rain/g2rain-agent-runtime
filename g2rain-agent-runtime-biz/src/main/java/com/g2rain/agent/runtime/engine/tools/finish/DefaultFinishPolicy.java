package com.g2rain.agent.runtime.engine.tools.finish;


import com.g2rain.agent.runtime.domain.graph.EdgeType;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.engine.tools.guard.SourceVerifier;
import com.g2rain.agent.runtime.engine.tools.guard.WorkingTree;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 根据产出、完成目标和证据状态判断节点是否可以结束。
 *
 * <p>顺序：产出非空 → 未收口证据 → 必填 outputs 与来源 → 节点完成目标（target 工具须已完成）
 * → 无目标且无必填产出时本节点或上游须有成功的业务结果。target 仍只认本节点与委派前置节点。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Component
@RequiredArgsConstructor
public class DefaultFinishPolicy implements FinishPolicy {

    /**
     * JSON 编解码：读工作区节点值。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 检查输出来源是否满足契约声明的引用规则。
     */
    private final SourceVerifier sourceVerifier;

    /**
     * 读委派前置节点证据 / outputs。
     */
    private final RuntimeStateFacade stateFacade;

    /**
     * 读本节点与上游成功业务结果（含委派）。
     */
    private final EvidenceReader evidenceReader;

    /**
     * 评估是否允许 finish。
     *
     * @param context 评估入参
     * @return 允许或拒绝及原因
     */
    @Override
    public FinishDecision evaluate(FinishContext context) {
        Object o = context.output();
        // 产出为空直接拒
        if (Objects.isNull(o) || (o instanceof String t && Strings.isBlank(t))) {
            return FinishDecision.reject(ModelHint.FINISH_MISSING_OUTPUT.text());
        }

        if (hasOpenEvidence(context.node())) {
            return FinishDecision.reject(ModelHint.FINISH_OPEN_EVIDENCE.text());
        }

        FinishDecision outputs = requiredOutputs(context);
        if (!outputs.allowed()) {
            return outputs;
        }

        // 有完成目标：目标写工具须已成功
        String target = context.target();
        if (Objects.nonNull(target)) {
            return targetDone(context, target)
                ? FinishDecision.allow()
                : FinishDecision.reject(ModelHint.FINISH_NEED_TARGET.text("tool", target));
        }

        // 无完成目标、契约也没有必填产出：本节点或上游须有成功业务结果（空结果也算）
        if (lacksRequiredOutputs(context.contract()) && context.expectsBusinessTools() && !anyBusinessDone(context)) {
            return FinishDecision.reject(ModelHint.FINISH_NEED_BUSINESS.text());
        }

        return FinishDecision.allow();
    }

    /**
     * 契约必填 outputs 齐全且来源校验通过。
     *
     * @param context 结束判定现场
     * @return 允许结束或拒绝原因
     */
    private FinishDecision requiredOutputs(FinishContext context) {
        SkillContract contract = context.contract();
        if (Objects.isNull(contract)) {
            return FinishDecision.allow();
        }

        Map<String, OutputSpec> outputs = contract.getOutputs();
        if (Collections.isEmpty(outputs)) {
            return FinishDecision.allow();
        }

        NodeScope node = context.node();
        ToolExecutionContext execution = context.execution();
        // 只查必填产出：依次要求有值、来源类型合规、常量一致、来源可溯
        for (Map.Entry<String, OutputSpec> entry : outputs.entrySet()) {
            OutputSpec spec = entry.getValue();
            if (!spec.isRequired()) {
                continue;
            }

            String key = entry.getKey();
            Sourced<?> sourced = node.outputs().get(key);
            if (Objects.isNull(sourced) || Strings.isBlank(String.valueOf(sourced.value()))) {
                return FinishDecision.reject(ModelHint.FINISH_OUTPUT_REQUIRED.text("key", key));
            }

            if (!spec.allows(sourced.source().type())) {
                return FinishDecision.reject(ModelHint.FINISH_OUTPUT_SOURCE_TYPE.text("key", key));
            }

            if (sourced.source().type() == SourceType.CONTRACT) {
                if (Objects.isNull(spec.getConstant())
                    || !JSON.nodesEqual(spec.getConstant(), JSON.obj2node(sourced.value()))) {
                    return FinishDecision.reject(ModelHint.FINISH_OUTPUT_CONST.text("key", key));
                }
            }

            if (!sourceVerifier.verify(sourced, execution, WorkingTree.of(execution))) {
                return FinishDecision.reject(ModelHint.FINISH_OUTPUT_SOURCE.text("key", key));
            }
        }

        return FinishDecision.allow();
    }

    /**
     * 契约是否没有必填 output；只声明了非必填产出时，节点可能一个都不填，不能据此免去业务调用要求。
     *
     * @param contract 技能契约；可空
     * @return 空契约、空 outputs 或全部非必填为 {@code true}
     */
    private static boolean lacksRequiredOutputs(@Nullable SkillContract contract) {
        return Objects.isNull(contract) || Collections.isEmpty(contract.getOutputs())
            || contract.getOutputs().values().stream().noneMatch(OutputSpec::isRequired);
    }

    /**
     * 目标写工具是否已在本节点或其委派前置节点完成。
     *
     * @param context 结束判定现场
     * @param target  目标工具注册名
     * @return 已有完成证据
     */
    private boolean targetDone(FinishContext context, String target) {
        EvidenceHead local = latest(context.node(), target);
        if (Objects.nonNull(local) && local.done()) {
            return true;
        }

        ToolExecutionContext execution = context.execution();
        String nodeId = context.nodeId();
        if (Strings.isBlank(nodeId)) {
            return false;
        }

        return execution.getGraph().getEdges().stream()
            .filter(edge -> edge.getType() == EdgeType.DELEGATE && Objects.equals(nodeId, edge.getTo()))
            .map(edge -> stateFacade.evidenceOf(execution.getFrame().turn(), edge.getFrom()))
            .flatMap(List::stream)
            .filter(head -> Objects.equals(target, head.toolName()))
            .anyMatch(EvidenceHead::done);
    }

    /**
     * 本节点或上游（含委派）是否已有成功的业务结果；结果为空也算。
     *
     * @param context 结束判定现场
     * @return 存在成功业务结果
     */
    private boolean anyBusinessDone(FinishContext context) {
        return Collections.isNotEmpty(evidenceReader.successfulEvidenceNewestFirst(context.execution()));
    }

    /**
     * 本节点某工具最近一条证据。
     *
     * @param node     节点视图
     * @param toolName 工具名；可空
     * @return 最近证据；工具名为空或没有该工具的证据时为 {@code null}
     */
    private static @Nullable EvidenceHead latest(NodeScope node, @Nullable String toolName) {
        if (Strings.isBlank(toolName)) {
            return null;
        }

        EvidenceHead last = null;
        for (EvidenceHead head : node.evidence()) {
            if (toolName.equals(head.toolName())) {
                last = head;
            }
        }

        return last;
    }

    /**
     * 节点是否仍有未收口证据。
     *
     * @param node 节点视图
     * @return 存在 STARTED / UNKNOWN 类状态
     */
    private static boolean hasOpenEvidence(NodeScope node) {
        return node.evidence().stream().anyMatch(head ->
            head.status() == EvidenceStatus.STARTED
                || head.status() == EvidenceStatus.UNKNOWN
                || head.status() == EvidenceStatus.UNKNOWN_PRE_CALL
        );
    }
}
