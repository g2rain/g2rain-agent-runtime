package com.g2rain.agent.runtime.engine.tools.finish;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.flow.finalize.TableMaterial;
import com.g2rain.agent.runtime.engine.state.EntityExtractor;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 节点收口：先过 {@link FinishPolicy}，通过后落产出并沉淀实体。
 *
 * <p>模型调用 {@code builtin_node_finish} 与工具契约 {@code returnDirect} 命中共用这一处，
 * 两条路径的完成规则一致。门槛未过时只记拒绝原因，节点仍可继续循环。</p>
 *
 * @author alpha
 * @since 2026/10/24
 */
@Component
@RequiredArgsConstructor
public class NodeFinisher {

    /**
     * finish 门槛（必填产出、节点完成目标等）。
     */
    private final FinishPolicy finishPolicy;

    /**
     * 完成后沉淀 output 实体候选与 share。
     */
    private final EntityExtractor entityExtractor;

    /**
     * 证据是否在本节点或上游可达。
     */
    private final EvidenceReader evidenceReader;

    /**
     * 读取完整证据报文。
     */
    private final RuntimeStateFacade stateFacade;

    /**
     * tables 条数上限。
     */
    private final RuntimeProperties properties;

    /**
     * 尝试完成节点。没有表格引用。
     *
     * @param ctx    节点执行现场
     * @param output 节点正式产出
     * @return 已完成为 {@code true}；被拒为 {@code false}，原因见 {@link ToolExecutionContext#getFinishRejectedReason()}
     */
    public boolean finish(ToolExecutionContext ctx, @Nullable String output) {
        return finish(ctx, output, List.of());
    }

    /**
     * 尝试完成节点。{@code tables} 在门槛通过后校验，不合法则拒绝且节点不完成。
     *
     * @param ctx    节点执行现场
     * @param output 节点正式产出文案；可空
     * @param tables 结论引用的表格；可空
     * @return 已完成为 {@code true}；门槛未过为 {@code false}
     */
    public boolean finish(ToolExecutionContext ctx, @Nullable String output, @Nullable List<TableRef> tables) {
        FinishDecision decision = finishPolicy.evaluate(new FinishContext(output, ctx));
        if (!decision.allowed()) {
            ctx.applyFinishRejected(Objects.requireNonNullElse(decision.reason(), ModelHint.FINISH_REJECTED.text()));
            return false;
        }

        List<TableRef> refs = Objects.requireNonNullElse(tables, List.of());
        requireTables(ctx, refs);
        entityExtractor.requireShareable(ctx.contract());
        ctx.getNode().setResultTables(new ArrayList<>(refs));
        ctx.applyFinish(output);
        stateFacade.captureOutputs(ctx.scope(), ctx.contract());
        // 技能有写工具、节点却无完成目标就结束：观察规划漏填 target 的频率
        if (Objects.isNull(ctx.getTarget()) && ctx.hasWriteTools()) {
            Trace.at(TraceStage.NODE, "finished_without_target")
                .kv("nodeId", ctx.getNodeId())
                .kv("skillKey", ctx.getSkillKey())
                .info();
        }
        return true;
    }

    /**
     * 校验 tables：条数、证据可达、路径取到数组或对象，且要显示的列都是数据中的字段。
     *
     * @param ctx  节点执行现场
     * @param refs 表格引用
     */
    private void requireTables(ToolExecutionContext ctx, List<TableRef> refs) {
        if (refs.isEmpty()) {
            return;
        }
        if (refs.size() > properties.getReact().getFinishTablesMax()) {
            throw rejected(ModelHint.NEXT_FINISH_TABLE_COUNT);
        }
        for (TableRef ref : refs) {
            String evidenceId = ref.evidenceId();
            if (Strings.isBlank(evidenceId)) {
                throw rejected(ModelHint.NEXT_FINISH_TABLE_EVIDENCE);
            }
            if (!evidenceReader.reachable(ctx, evidenceId)) {
                throw rejected(ModelHint.NEXT_FINISH_TABLE_REACHABLE);
            }
            JsonNode payload = stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), evidenceId);
            JsonNode at = TableMaterial.locate(payload, ref.path());
            if (TableMaterial.notTabular(at)) {
                throw rejected(ModelHint.NEXT_FINISH_TABLE_PATH);
            }
            requireColumns(ref.columns(), TableMaterial.fields(Objects.requireNonNull(at)));
        }
    }

    /**
     * 校验要显示的列：至少一列，字段须在数据中存在；数据为空时没有字段可对照，只要求有列。
     *
     * @param columns 要显示的列
     * @param fields  数据中的字段
     */
    private static void requireColumns(List<TableRef.Column> columns, List<String> fields) {
        // 模型可能漏填 field，用数据中的字段名去比对
        boolean known = fields.isEmpty()
            || columns.stream().allMatch(column -> fields.stream().anyMatch(field -> field.equals(column.field())));
        if (columns.isEmpty() || !known) {
            throw new ToolRejectedException(RuntimeErrorCode.FINISH_TABLE_INVALID,
                ModelHint.NEXT_FINISH_TABLE_COLUMNS.text("fields", String.join(", ", fields)));
        }
    }

    /**
     * tables 不合法。
     *
     * @param next 给模型的下一步
     * @return 拒绝异常
     */
    private static ToolRejectedException rejected(ModelHint next) {
        return new ToolRejectedException(RuntimeErrorCode.FINISH_TABLE_INVALID, next.text());
    }
}
