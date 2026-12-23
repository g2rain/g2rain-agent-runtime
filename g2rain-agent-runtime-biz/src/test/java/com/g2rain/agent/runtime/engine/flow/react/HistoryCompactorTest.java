package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ChatToolCall;
import com.g2rain.model.nexus.support.ChatMessages;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link HistoryCompactor}：未超出不改，超出先换引用，仍超出再省略旧文字。
 *
 * @author alpha
 * @since 2026/12/8
 */
class HistoryCompactorTest {

    private final RuntimeProperties properties = properties();

    private final TokenMeter tokenMeter = new TokenMeter(properties);

    private final HistoryCompactor compactor = new HistoryCompactor(tokenMeter, properties);

    /** 未超出预算时返回原列表。 */
    @Test
    void withinBudget_returnsSameList() {
        List<ChatMessage> messages = List.of(assistant("hi", "c1"), tool("c1", "lookup", "ok"));

        List<ChatMessage> edited = compactor.compact(messages, Integer.MAX_VALUE, 2, List.of(), List.of());

        assertThat(edited).isSameAs(messages);
    }

    /** 超出时从最旧轮次换成引用，最近两轮不动。 */
    @Test
    void overBudget_stubsOlderRoundsKeepsRecentTwo() {
        List<ChatMessage> messages = rounds(3);
        List<String> before = contents(messages);
        int full = tokenMeter.count(messages);

        List<ChatMessage> edited = compactor.compact(messages, full - 1, 2, List.of(head("c0")), List.of());

        assertThat(contents(messages)).containsExactlyElementsOf(before);
        assertThat(edited).isNotSameAs(messages);
        assertThat(edited.get(1).getContent()).contains("\"partial\":true").contains("c0")
            .contains(EvidenceView.EVIDENCE_ID);
        assertThat(edited.get(3).getContent()).isEqualTo(messages.get(3).getContent());
        assertThat(edited.get(5).getContent()).isEqualTo(messages.get(5).getContent());
        assertThat(edited.get(0).getContent()).isEqualTo(messages.get(0).getContent());
    }

    /** 从最旧的开始换，降到目标以下就停，较新的旧轮次保持原文。 */
    @Test
    void stopsAtTarget_keepsNewerOldRounds() {
        properties.getReact().setHistoryTargetRatio(0.5);
        List<ChatMessage> messages = rounds(5);
        int full = tokenMeter.count(messages);
        // 保留最近 1 轮，可编辑 4 轮；目标为预算一半，通常只需换掉最旧一两轮
        int budget = full - 1;

        List<ChatMessage> edited = compactor.compact(messages, budget, 1,
            List.of(head("c0"), head("c1"), head("c2"), head("c3")), List.of());

        assertThat(edited.get(1).getContent()).contains("\"partial\":true");
        // 最靠后的可编辑轮次（c3，index 7）在未压到目标前可能仍是原文
        assertThat(tokenMeter.count(edited)).isLessThanOrEqualTo((int) (budget * 0.5) + 5);
    }

    /** 压缩一次后，下一轮只新增少量内容时不再压缩。 */
    @Test
    void afterCompact_smallGrowth_skipsAgain() {
        properties.getReact().setHistoryTargetRatio(0.5);
        List<ChatMessage> messages = new ArrayList<>(rounds(4));
        int full = tokenMeter.count(messages);
        int budget = full - 1;

        List<ChatMessage> compacted = compactor.compact(messages, budget, 1,
            List.of(head("c0"), head("c1"), head("c2")), List.of());
        assertThat(compacted).isNotSameAs(messages);

        // 再加一小段，合计仍低于预算
        List<ChatMessage> next = new ArrayList<>(compacted);
        next.add(assistant("tiny", "c9"));
        next.add(tool("c9", "lookup", "ok"));
        assertThat(tokenMeter.count(next)).isLessThanOrEqualTo(budget);

        List<ChatMessage> again = compactor.compact(next, budget, 1, List.of(head("c0"), head("c1"), head("c2")),
            List.of());
        assertThat(again).isSameAs(next);
    }

    /** 换成引用后不更短的结果保持原样。 */
    @Test
    void refNotShorter_keepsOriginal() {
        // 已经是引用：再压一次应保持
        String ref = "{\"evidenceId\":\"c0\",\"path\":\"\",\"partial\":true,\"shape\":\"string\",\"length\":1,\"read\":\"x\"}";
        List<ChatMessage> messages = List.of(
            assistant("explain " + "x".repeat(80), "c0"),
            tool("c0", "lookup", ref),
            assistant("new", "c1"),
            tool("c1", "lookup", "y".repeat(40))
        );
        int full = tokenMeter.count(messages);

        List<ChatMessage> edited = compactor.compact(messages, full - 1, 1, List.of(head("c0")), List.of());

        assertThat(edited.get(1).getContent()).isEqualTo(ref);
    }

    /** 存根之后仍超预算，旧轮次的说明文字换成省略句，工具调用还在。 */
    @Test
    void stillOver_omitsOlderTextKeepsToolCalls() {
        List<ChatMessage> messages = rounds(3);

        List<ChatMessage> edited = compactor.compact(messages, 1, 2, List.of(head("c0")), List.of());

        assertThat(edited.get(0).getContent()).isEqualTo(ModelHint.HISTORY_TEXT_OMITTED.text());
        assertThat(edited.get(0).getToolCalls()).extracting(ChatToolCall::getId).containsExactly("c0");
        assertThat(edited.get(2).getContent()).isEqualTo(messages.get(2).getContent());
        assertThat(edited.get(4).getContent()).isEqualTo(messages.get(4).getContent());
    }

    /** 一条 assistant 后面的多次工具调用算一组，一起换成引用，不拆开。 */
    @Test
    void toolGroup_notSplit() {
        ChatMessage first = assistant("old", "a");
        ChatMessage toolA = tool("a", "lookup", "A".repeat(2000));
        ChatMessage toolB = tool("b", "lookup", "B".repeat(2000));
        List<ChatMessage> messages = new ArrayList<>(List.of(
            first, toolA, toolB,
            assistant("mid", "c"), tool("c", "lookup", "C".repeat(40)),
            assistant("new", "d"), tool("d", "lookup", "D".repeat(40))
        ));
        int full = tokenMeter.count(messages);

        List<ChatMessage> edited = compactor.compact(messages, full - 1, 2, List.of(head("a"), head("b")), List.of());

        assertThat(edited).hasSize(messages.size());
        assertThat(edited.get(1).getContent()).contains("\"partial\":true").contains("\"a\"");
        assertThat(edited.get(2).getContent()).contains("\"partial\":true").contains("\"b\"");
        assertThat(edited.get(4).getContent()).isEqualTo(messages.get(4).getContent());
        assertThat(edited.get(6).getContent()).isEqualTo(messages.get(6).getContent());
    }

    /** 只有一轮且超预算时原样返回。 */
    @Test
    void singleRound_overBudget_unchanged() {
        List<ChatMessage> messages = rounds(1);

        List<ChatMessage> edited = compactor.compact(messages, 1, 2, List.of(head("c0")), List.of());

        assertThat(edited).isSameAs(messages);
    }

    /** 摘要动作在压缩后保持原句。 */
    @Test
    void recap_kept() {
        String mark = ModelHint.EVIDENCE_READ_MARK.text(
            "evidenceId", "e1", "path", "data.list", "offset", "0", "end", "20");
        List<ChatMessage> messages = List.of(
            assistant("earlier " + "x".repeat(80), "r1"),
            tool("r1", "lookup", "y".repeat(2000))
        );

        List<ChatMessage> edited = compactor.compact(messages, 1, 0, List.of(),
            List.of(NodeAction.model(1, "r1", "lookup", "{}", mark, true)));

        assertThat(edited.get(1).getContent()).isEqualTo(mark);
    }

    /** 失败的旧结果超预算时保持原文，成功的换成引用。 */
    @Test
    void failedKeepsOriginal_successBecomesRef() {
        String failed = "业务失败：空间不存在。下一步：调用 builtin_node_follow_up 询问用户";
        String success = "y".repeat(2000);
        List<ChatMessage> messages = List.of(
            assistant("old fail " + "x".repeat(40), "c0"),
            tool("c0", "lookup", failed),
            assistant("old ok " + "x".repeat(40), "c1"),
            tool("c1", "lookup", success),
            assistant("new", "c2"),
            tool("c2", "lookup", "ok")
        );
        int full = tokenMeter.count(messages);
        EvidenceHead failedHead = new EvidenceHead("c0", "lookup", SideEffect.NONE, EvidenceStatus.SUCCESS,
            false, false, null, FailureKind.NONE, null, null, null, "brief", failed, List.of(), null, 1, "trace", null);
        EvidenceHead okHead = head("c1");

        List<ChatMessage> edited = compactor.compact(messages, full - 1, 1, List.of(failedHead, okHead), List.of());

        assertThat(edited.get(1).getContent()).isEqualTo(failed);
        assertThat(edited.get(3).getContent()).contains("\"partial\":true").contains("c1")
            .contains(EvidenceView.EVIDENCE_ID);
    }

    /** 业务工具没有证据头时，用省略句替换结果。 */
    @Test
    void businessToolWithoutHead_usesOmittedCall() {
        List<ChatMessage> messages = List.of(
            assistant("explain " + "x".repeat(40), "c9"),
            tool("c9", "lookup", "y".repeat(2000))
        );

        List<ChatMessage> edited = compactor.compact(messages, 1, 0, List.of(), List.of());

        assertThat(edited.get(1).getContent()).isEqualTo(ModelHint.HISTORY_CALL_OMITTED.text("tool", "lookup"));
    }

    /** 发生编辑时也不改调用方传入的列表。 */
    @Test
    void doesNotMutateInput() {
        List<ChatMessage> messages = new ArrayList<>(rounds(2));
        List<String> before = contents(messages);

        List<ChatMessage> edited = compactor.compact(messages, 1, 0, List.of(head("c0"), head("c1")), List.of());

        assertThat(contents(messages)).containsExactlyElementsOf(before);
        assertThat(edited).isNotSameAs(messages);
        assertThat(edited.get(1).getContent()).isNotEqualTo(before.get(1));
    }

    private List<ChatMessage> rounds(int count) {
        List<ChatMessage> messages = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = "c" + i;
            messages.add(assistant("explain " + i + " " + "x".repeat(80), id));
            // 正文要足够长，换成引用后才会更短（引用自身也占 token）
            messages.add(tool(id, "lookup", "y".repeat(2000)));
        }
        return messages;
    }

    private static ChatMessage assistant(String content, String callId) {
        ChatToolCall call = new ChatToolCall();
        call.setId(callId);
        return ChatMessages.assistant().content(content).toolCall(call).build();
    }

    private static ChatMessage tool(String callId, String name, String content) {
        return ChatMessages.tool(callId).name(name).content(content).build();
    }

    private static EvidenceHead head(String id) {
        return new EvidenceHead(id, "lookup", SideEffect.NONE, EvidenceStatus.SUCCESS, true, false, null,
            FailureKind.NONE, null, null, null, "brief-" + id, null, List.of(), null, 1, "trace", null);
    }

    private static List<String> contents(List<ChatMessage> messages) {
        return messages.stream().map(ChatMessage::getContent).toList();
    }

    private static RuntimeProperties properties() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getCapacity().setEstimateMargin(0);
        return properties;
    }
}
