package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.enums.MessageRole;
import com.g2rain.model.nexus.schema.ChatMessage;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 节点历史编辑：超预算时从旧轮次把成功的业务工具结果换成引用，仍超再省略旧轮次的说明文字。
 *
 * <p>一轮是一条 assistant 消息和紧跟其后的 tool 消息，整组一起处理，不拆开。最近若干轮保持原样。
 * 未成功（失败、被拒、超时）的结果保持原文，避免丢掉失败原因与下一步。
 * 压缩到预算的 {@code historyTargetRatio} 比例为止，避免每轮都压缩。
 * 不修改调用方传入的列表；没有发生编辑时返回原列表。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
@Component
@RequiredArgsConstructor
public class HistoryCompactor {

    /**
     * 实际发生编辑时的轨迹事件。
     */
    private static final String EVENT = "history_compacted";

    /**
     * 轨迹：处理了多少个旧轮次。
     */
    private static final String ROUNDS = "rounds";

    /**
     * 轨迹：编辑前的 token。
     */
    private static final String BEFORE = "before";

    /**
     * 轨迹：编辑后的 token。
     */
    private static final String AFTER = "after";

    /**
     * 序列化引用。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 给消息列表计数。
     */
    private final TokenMeter tokenMeter;

    /**
     * 历史目标比例与引用结构配置。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 编辑消息列表。未超出预算、没有可编辑的旧轮次、或编辑后内容没有变化时，返回原列表。
     *
     * @param messages      按轮次排好的消息；不修改
     * @param historyBudget 历史 token 预算
     * @param keepRounds    从列表末尾保留的轮数，这些轮次不编辑
     * @param evidence      本节点证据头，用来识别业务工具结果；可空
     * @param actions       本节点动作，按调用 id 取摘要；可空
     * @return 编辑后的新列表；未编辑时为入参本身
     */
    public List<ChatMessage> compact(List<ChatMessage> messages, int historyBudget, int keepRounds,
                                     @Nullable List<EvidenceHead> evidence, @Nullable List<NodeAction> actions) {
        // 空列表没有可编辑的内容
        if (Collections.isEmpty(messages)) {
            return messages;
        }
        int budget = Math.max(historyBudget, 0);
        int before = tokenMeter.count(messages);
        // 未超出：原样返回，连列表对象都不换
        if (before <= budget) {
            return messages;
        }
        List<Round> rounds = roundsOf(messages);
        int keep = Math.clamp(keepRounds, 0, rounds.size());
        int editable = rounds.size() - keep;
        // 要保留的轮次已经盖住全部，最近一轮即使超预算也留着
        if (editable == 0) {
            return messages;
        }
        // 压缩目标：预算 × 比例，攒出余量避免下一轮立刻再压
        int target = Math.max(1, (int) (budget * runtimeProperties.getReact().getHistoryTargetRatio()));
        List<ChatMessage> edited = new ArrayList<>(messages);
        Map<String, EvidenceHead> heads = headsOf(evidence);
        Map<String, NodeAction> byCall = actionsOf(actions);
        int tokens = before;
        // 第一步：从最旧轮次把工具结果换成引用，降到目标以下就停
        boolean changed = replaceTools(edited, rounds, editable, heads, byCall, target, tokens);
        tokens = tokenMeter.count(edited);
        // 第二步：换完仍超预算，省略旧轮次 assistant 的说明文字，降到目标以下就停
        if (tokens > budget) {
            changed = omitText(edited, rounds, editable, target, tokens) || changed;
            tokens = tokenMeter.count(edited);
        }
        // 第三步：仍超也到此为止，不再拆最近的轮次
        if (!changed) {
            return messages;
        }
        Trace.at(TraceStage.REACT, EVENT)
            .kv(ROUNDS, editable)
            .kv(BEFORE, before)
            .kv(AFTER, tokens)
            .info();
        return edited;
    }

    /**
     * 从最旧轮次开始把 tool 消息换成引用或省略句，合计降到目标以下就停。
     *
     * @param copy     消息副本
     * @param rounds   轮次下标
     * @param editable 从开头算起可编辑的轮数
     * @param heads    证据 id 到证据头
     * @param actions  调用 id 到节点动作
     * @param target   压缩目标 token
     * @param tokens   编辑前的合计 token
     * @return 有消息被换过为 {@code true}
     */
    private boolean replaceTools(List<ChatMessage> copy, List<Round> rounds, int editable,
                                 Map<String, EvidenceHead> heads, Map<String, NodeAction> actions,
                                 int target, int tokens) {
        boolean changed = false;
        int current = tokens;
        RuntimeProperties.React react = runtimeProperties.getReact();
        for (int r = 0; r < editable && current > target; r++) {
            Round round = rounds.get(r);
            for (int i = round.start + 1; i < round.end && current > target; i++) {
                ChatMessage tool = copy.get(i);
                String content = Objects.toString(tool.getContent(), "");
                String replacement = replacementOf(tool, content, heads, actions, react);
                if (replacement.equals(content)) {
                    continue;
                }
                int before = tokenMeter.count(content);
                int after = tokenMeter.count(replacement);
                // 换成引用后并不更短则保持原样
                if (after >= before) {
                    continue;
                }
                copy.set(i, withContent(tool, replacement));
                current += after - before;
                changed = true;
            }
        }
        return changed;
    }

    /**
     * 从最旧轮次开始把 assistant 的自由文字换成省略说明，降到目标以下就停。
     *
     * @param copy     消息副本
     * @param rounds   轮次下标
     * @param editable 从开头算起可编辑的轮数
     * @param target   压缩目标 token
     * @param tokens   当前合计 token
     * @return 有消息被换过为 {@code true}
     */
    private boolean omitText(List<ChatMessage> copy, List<Round> rounds, int editable, int target, int tokens) {
        boolean changed = false;
        int current = tokens;
        String omitted = ModelHint.HISTORY_TEXT_OMITTED.text();
        for (int r = 0; r < editable && current > target; r++) {
            int index = rounds.get(r).start;
            ChatMessage assistant = copy.get(index);
            String content = Objects.toString(assistant.getContent(), "");
            if (Strings.isBlank(content) || omitted.equals(content)) {
                continue;
            }
            int before = tokenMeter.count(content);
            int after = tokenMeter.count(omitted);
            if (after >= before) {
                continue;
            }
            copy.set(index, withContent(assistant, omitted));
            current += after - before;
            changed = true;
        }
        return changed;
    }

    /**
     * 一条 tool 消息的替换正文：业务工具换成证据引用；有读取说明的用说明；其余用省略句。
     *
     * @param tool    tool 消息
     * @param content 当前正文
     * @param heads   证据 id 到证据头
     * @param actions 调用 id 到节点动作
     * @param react   引用结构配置
     * @return 替换后的正文；应保持原样时等于 {@code content}
     */
    private String replacementOf(ChatMessage tool, String content, Map<String, EvidenceHead> heads,
                                 Map<String, NodeAction> actions, RuntimeProperties.React react) {
        String callId = Objects.toString(tool.getToolCallId(), "");
        EvidenceHead head = heads.get(callId);
        if (Objects.nonNull(head)) {
            // 失败、被拒、超时保留原文，里面是失败原因与下一步
            if (!head.done()) {
                return content;
            }
            // 已经是引用则保持原样
            if (isRef(content)) {
                return content;
            }
            return evidenceRef(head.evidenceId(), content, react);
        }
        NodeAction action = actions.get(callId);
        if (Objects.nonNull(action) && action.recap()) {
            return action.message();
        }
        return ModelHint.HISTORY_CALL_OMITTED.text("tool", Objects.toString(tool.getName(), ""));
    }

    /**
     * 把当前正文收成与工具观测相同的证据引用。
     *
     * @param evidenceId 证据 id
     * @param content    消息现有正文
     * @param react      引用结构配置
     * @return 引用 JSON 文本
     */
    private static String evidenceRef(String evidenceId, String content, RuntimeProperties.React react) {
        JsonNode data;
        try {
            data = JSON.parse(content);
        } catch (RuntimeException _) {
            data = JsonNodeFactory.instance.stringNode(content);
        }
        return JSON.obj2str(EvidenceView.of(evidenceId, "", data, react));
    }

    /**
     * 正文是否已是证据引用；只负责解析文本，判定交给 {@link EvidenceView#isRef}。
     *
     * @param content 消息正文
     * @return 已是引用为 {@code true}
     */
    private static boolean isRef(String content) {
        if (Strings.isBlank(content)) {
            return false;
        }
        try {
            return EvidenceView.isRef(JSON.parse(content));
        } catch (RuntimeException _) {
            return false;
        }
    }

    /**
     * 复制一条消息并换成新正文。工具调用列表原样带上，不改里面的元素。
     *
     * @param source  原消息
     * @param content 新正文
     * @return 新消息
     */
    private static ChatMessage withContent(ChatMessage source, String content) {
        ChatMessage copy = new ChatMessage();
        copy.setRole(source.getRole());
        copy.setContent(content);
        copy.setName(source.getName());
        copy.setToolCallId(source.getToolCallId());
        copy.setToolCalls(source.getToolCalls());
        return copy;
    }

    /**
     * 证据头按证据 id 索引。同一个 id 出现多次时留第一条。
     *
     * @param evidence 证据头；可空
     * @return 证据 id 到证据头
     */
    private static Map<String, EvidenceHead> headsOf(@Nullable List<EvidenceHead> evidence) {
        Map<String, EvidenceHead> heads = new LinkedHashMap<>();
        if (Objects.isNull(evidence)) {
            return heads;
        }
        for (EvidenceHead head : evidence) {
            if (Strings.isNotBlank(head.evidenceId())) {
                heads.putIfAbsent(head.evidenceId(), head);
            }
        }
        return heads;
    }

    /**
     * 动作按调用 id 索引。同一个 id 出现多次时留第一条。
     *
     * @param actions 节点动作；可空
     * @return 调用 id 到动作
     */
    private static Map<String, NodeAction> actionsOf(@Nullable List<NodeAction> actions) {
        Map<String, NodeAction> byCall = new LinkedHashMap<>();
        if (Objects.isNull(actions)) {
            return byCall;
        }
        for (NodeAction action : actions) {
            if (Strings.isNotBlank(action.callId())) {
                byCall.putIfAbsent(action.callId(), action);
            }
        }
        return byCall;
    }

    /**
     * 按 assistant 及其后连续的 tool 消息切轮次。用户消息和其他角色不单独成轮。
     *
     * @param messages 消息列表
     * @return 轮次下标，按出现顺序
     */
    private static List<Round> roundsOf(List<ChatMessage> messages) {
        List<Round> rounds = new ArrayList<>();
        int i = 0;
        int n = messages.size();
        while (i < n) {
            if (messages.get(i).getRole() != MessageRole.ASSISTANT) {
                i++;
                continue;
            }
            int end = i + 1;
            while (end < n && messages.get(end).getRole() == MessageRole.TOOL) {
                end++;
            }
            rounds.add(new Round(i, end));
            // 下一轮从这组 tool 消息之后开始
            i = end;
        }
        return rounds;
    }

    /**
     * 一轮在消息列表里的下标区间：{@code [start, end)}，start 是 assistant。
     *
     * @param start assistant 下标
     * @param end   这组最后一条 tool 的下一个下标
     */
    private record Round(int start, int end) {
    }
}
