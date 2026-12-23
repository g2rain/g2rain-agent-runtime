package com.g2rain.agent.runtime.engine.flow.finalize;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.agent.runtime.support.tool.ExternalContent;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 从本轮上下文拼装 GoalGate 证据包：用户目标、任务图各节点事实与最近对话。
 *
 * @author alpha
 * @since 2026/8/21
 */
public final class GoalEvidenceAssembler {

    /**
     * 报文序列化。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 禁止实例化：只提供静态组装。
     */
    private GoalEvidenceAssembler() {

    }

    /**
     * 从本轮上下文组装证据包。
     *
     * @param ctx        本轮上下文
     * @param properties 运行配置；读窗口、单条上限与证据合计比例
     * @param tokenMeter 判断报文是否超限
     * @param catalog    能力目录；判断外部内容
     * @param evidenceOf 按节点 id 取证据头（含跨轮读回）
     * @param payloadOf  按证据 id 取完整报文
     * @return 证据包；节点、调用与对话尾受配置截断
     */
    public static GoalEvidencePack assemble(TurnContext ctx, RuntimeProperties properties, TokenMeter tokenMeter,
                                            CapabilityCatalog catalog, Function<String, List<EvidenceHead>> evidenceOf,
                                            Function<String, JsonNode> payloadOf) {
        RuntimeProperties.GoalGate cfg = properties.getGoalGate();
        TurnScope turn = ctx.getTurn();
        String goal = turn.task().map(TaskMetadata::getGoalSummary).filter(Strings::isNotBlank)
            .orElseGet(() -> {
                String raw = ctx.getRequest().getUserInput();
                String combined = turn.userInputWithAttachments(raw);
                return Objects.toString(combined, "");
            });

        Set<String> writable = Objects.requireNonNullElse(ctx.getSkills(), List.<Skill>of()).stream()
            .filter(skill -> !skill.writeTools().isEmpty())
            .map(Skill::skillKey)
            .collect(Collectors.toSet());

        List<TaskNode> graphNodes = Objects.requireNonNullElse(turn.graph().getNodes(), List.of());
        List<TaskNode> limited = graphNodes.stream()
            .filter(node -> Strings.isNotBlank(node.getNodeId()))
            .limit(Math.max(1, cfg.getNodeSummariesMax()))
            .toList();

        // 每个节点先取最近若干条成功调用，再从最后一个节点的最新一条往前分配全文预算
        List<List<Candidate>> byNode = new ArrayList<>(limited.size());
        for (TaskNode node : limited) {
            byNode.add(candidates(evidenceOf.apply(node.getNodeId()), cfg.getEvidencePerNodeMax(), payloadOf));
        }
        Map<Candidate, GoalNodeSummary.Call> decided = allocate(byNode, turn, ctx.getRequest().getModel(), properties,
            tokenMeter, catalog);

        List<GoalNodeSummary> nodes = new ArrayList<>(limited.size());
        for (int i = 0, n = limited.size(); i < n; i++) {
            TaskNode node = limited.get(i);
            List<GoalNodeSummary.Call> calls = byNode.get(i).stream().map(decided::get).toList();
            nodes.add(summaryOf(node, writable, calls, tables(node, payloadOf)));
        }
        String dialogueSummary = turn.summary().map(DialogueSummary::text).filter(Strings::isNotBlank).orElse(null);
        return new GoalEvidencePack(goal.trim(), nodes, turn.dialogue(cfg.getDialogueTail()), dialogueSummary);
    }

    /**
     * 节点最近的成功调用：从最新往前取满上限条就停，只读这些报文，再恢复成时间正序。
     *
     * @param heads     节点证据头，时间正序
     * @param max       条数上限
     * @param payloadOf 按证据 id 取完整报文
     * @return 候选调用，时间正序
     */
    private static List<Candidate> candidates(List<EvidenceHead> heads, int max,
                                              Function<String, JsonNode> payloadOf) {
        int limit = Math.max(0, max);
        if (limit == 0 || heads.isEmpty()) {
            return List.of();
        }
        // 从最新往前取，取满就停，避免先读出全部报文再截
        List<Candidate> newestFirst = new ArrayList<>(limit);
        for (int i = heads.size() - 1; i >= 0 && newestFirst.size() < limit; i--) {
            EvidenceHead head = heads.get(i);
            if (!head.done()) {
                continue;
            }
            JsonNode payload = payloadOf.apply(head.evidenceId());
            boolean hasPayload = JSON.hasValue(payload);
            boolean hasBrief = Strings.isNotBlank(head.resultBrief());
            if (!hasPayload && !hasBrief) {
                continue;
            }
            newestFirst.add(new Candidate(head, hasPayload ? payload : null));
        }
        // 恢复时间正序：旧在前、新在后
        List<Candidate> chronological = new ArrayList<>(newestFirst.size());
        for (int i = newestFirst.size() - 1; i >= 0; i--) {
            chronological.add(newestFirst.get(i));
        }
        return chronological;
    }

    /**
     * 从最后一个节点的最新一条往前分配：单条与合计都够时给全文，否则给摘要并标 truncated。
     * 输出仍保持节点顺序与时间顺序。
     *
     * @param byNode     各节点候选，节点与时间均正序
     * @param turn       本轮
     * @param model      本轮模型；可空
     * @param properties 运行配置
     * @param tokenMeter token 估算
     * @param catalog    能力目录
     * @return 候选到已决定的 Call
     */
    private static Map<Candidate, GoalNodeSummary.Call> allocate(List<List<Candidate>> byNode, TurnScope turn,
                                                                 @Nullable String model, RuntimeProperties properties,
                                                                 TokenMeter tokenMeter, CapabilityCatalog catalog) {
        int itemLimit = EvidenceView.itemLimit(turn, model, properties);
        int remaining = Math.max(1, (int) (EvidenceView.contextWindow(turn, model, properties)
            * properties.getGoalGate().getEvidenceMaxRatio()));
        Map<Candidate, GoalNodeSummary.Call> decided = new IdentityHashMap<>();

        // 分配顺序：最后一个节点 → 第一个；节点内最新 → 最旧
        for (int n = byNode.size() - 1; n >= 0; n--) {
            List<Candidate> calls = byNode.get(n);
            for (int c = calls.size() - 1; c >= 0; c--) {
                Candidate candidate = calls.get(c);
                GoalNodeSummary.Call call = decide(candidate, itemLimit, remaining, tokenMeter, catalog);
                decided.put(candidate, call);
                // 只有给出完整报文时扣合计预算；摘要不占全文配额
                if (!Boolean.TRUE.equals(call.truncated()) && Objects.nonNull(candidate.payload())) {
                    remaining = Math.max(0, remaining - tokenMeter.count(call.result()));
                }
            }
        }
        return decided;
    }

    /**
     * 单条：报文不超单条上限且合计还有余量时给全文；否则给摘要并标 truncated。
     *
     * @param candidate  候选
     * @param itemLimit  单条上限
     * @param remaining  合计剩余
     * @param tokenMeter token 估算
     * @param catalog    能力目录
     * @return 已决定的 Call
     */
    private static GoalNodeSummary.Call decide(Candidate candidate, int itemLimit, int remaining,
                                               TokenMeter tokenMeter, CapabilityCatalog catalog) {
        EvidenceHead head = candidate.head();
        JsonNode payload = candidate.payload();
        if (Objects.nonNull(payload)) {
            String text = payload.isString() ? payload.asString() : JSON.obj2str(payload);
            int tokens = tokenMeter.count(text);
            if (tokens <= itemLimit && tokens <= remaining) {
                if (catalog.external(head.toolName())) {
                    text = ExternalContent.wrap(head.toolName(), text);
                }
                return new GoalNodeSummary.Call(head.toolName(), text, null);
            }
        }
        return new GoalNodeSummary.Call(head.toolName(), Objects.toString(head.resultBrief(), ""), Boolean.TRUE);
    }

    /**
     * 单个节点的事实行。
     *
     * @param node     图节点
     * @param writable 有写工具的技能键
     * @param calls    节点最近的成功调用
     * @param tables   表格概要，不含行数据
     * @return 节点事实
     */
    private static GoalNodeSummary summaryOf(TaskNode node, Set<String> writable, List<GoalNodeSummary.Call> calls,
                                             List<GoalNodeSummary.TableBrief> tables) {
        return new GoalNodeSummary(
            node.getNodeId(),
            Strings.blankToNull(node.getTitle()),
            Strings.blankToNull(node.getObjective()),
            node.getStatus(),
            Strings.blankToNull(node.getTarget()),
            node.isTargetClaimed(),
            Strings.isNotBlank(node.getSkillKey()) && writable.contains(node.getSkillKey()),
            node.getDelegateDepth() > 0,
            Strings.blankToNull(node.getResult()),
            calls,
            tables
        );
    }

    /**
     * 节点引用的表格概要。证据读不到的条目跳过。
     *
     * @param node      图节点
     * @param payloadOf 按证据 id 取完整报文
     * @return 概要；没有可展示的表时为空列表
     */
    private static List<GoalNodeSummary.TableBrief> tables(TaskNode node, Function<String, JsonNode> payloadOf) {
        List<TableRef> refs = node.getResultTables();
        if (refs.isEmpty()) {
            return List.of();
        }
        List<GoalNodeSummary.TableBrief> briefs = new ArrayList<>();
        for (TableRef ref : refs) {
            if (Strings.isBlank(ref.evidenceId())) {
                continue;
            }
            JsonNode at = TableMaterial.locate(payloadOf.apply(ref.evidenceId()), ref.path());
            if (TableMaterial.notTabular(at)) {
                continue;
            }
            JsonNode body = Objects.requireNonNull(at);
            briefs.add(new GoalNodeSummary.TableBrief(Strings.blankToNull(ref.title()), TableMaterial.total(body),
                TableMaterial.titles(ref.columns())));
        }
        return briefs;
    }

    /**
     * 一次待分配的成功调用。
     *
     * @param head    证据头
     * @param payload 完整报文；没有时为 {@code null}
     */
    private record Candidate(EvidenceHead head, @Nullable JsonNode payload) {

    }
}
