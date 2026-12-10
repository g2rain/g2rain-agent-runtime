package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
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
 * {@link HistoryCompactor}：未超出不改，超出先换存根，仍超出再省略旧文字。
 *
 * @author alpha
 * @since 2026/12/8
 */
class HistoryCompactorTest {

    private final RuntimeProperties properties = properties();

    private final TokenMeter tokenMeter = new TokenMeter(properties);

    private final HistoryCompactor compactor = new HistoryCompactor(tokenMeter);

    /** 未超出预算时返回原列表。 */
    @Test
    void withinBudget_returnsSameList() {
        List<ChatMessage> messages = List.of(assistant("hi", "c1"), tool("c1", "lookup", "ok"));

        List<ChatMessage> edited = compactor.compact(messages, Integer.MAX_VALUE, 2, List.of(), List.of());

        assertThat(edited).isSameAs(messages);
    }

    /** 超出时先把旧轮次的工具结果换成存根，最近两轮不动。 */
    @Test
    void overBudget_stubsOlderRoundsKeepsRecentTwo() {
        List<ChatMessage> messages = rounds(3);
        List<String> before = contents(messages);
        int full = tokenMeter.count(messages);

        List<ChatMessage> edited = compactor.compact(messages, full - 1, 2, List.of(head("c0")), List.of());

        assertThat(contents(messages)).containsExactlyElementsOf(before);
        assertThat(edited).isNotSameAs(messages);
        assertThat(edited.get(1).getContent()).contains("\"stub\":true").contains("c0").contains("brief-c0");
        assertThat(edited.get(3).getContent()).isEqualTo(messages.get(3).getContent());
        assertThat(edited.get(5).getContent()).isEqualTo(messages.get(5).getContent());
        assertThat(edited.get(0).getContent()).isEqualTo(messages.get(0).getContent());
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

    /** 一条 assistant 后面的多次工具调用算一组，一起换成存根，不拆开。 */
    @Test
    void toolGroup_notSplit() {
        ChatMessage first = assistant("old", "a");
        ChatMessage toolA = tool("a", "lookup", "A".repeat(200));
        ChatMessage toolB = tool("b", "lookup", "B".repeat(200));
        List<ChatMessage> messages = new ArrayList<>(List.of(
            first, toolA, toolB,
            assistant("mid", "c"), tool("c", "lookup", "C".repeat(40)),
            assistant("new", "d"), tool("d", "lookup", "D".repeat(40))
        ));
        int full = tokenMeter.count(messages);

        List<ChatMessage> edited = compactor.compact(messages, full - 1, 2, List.of(head("a"), head("b")), List.of());

        assertThat(edited).hasSize(messages.size());
        assertThat(edited.get(1).getContent()).contains("\"stub\":true").contains("\"a\"");
        assertThat(edited.get(2).getContent()).contains("\"stub\":true").contains("\"b\"");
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
            tool("r1", "lookup", "y".repeat(200))
        );

        List<ChatMessage> edited = compactor.compact(messages, 1, 0, List.of(),
            List.of(NodeAction.model(1, "r1", "lookup", "{}", mark, true)));

        assertThat(edited.get(1).getContent()).isEqualTo(mark);
    }

    /** 业务工具没有证据头时，用省略句替换结果。 */
    @Test
    void businessToolWithoutHead_usesOmittedCall() {
        List<ChatMessage> messages = List.of(
            assistant("explain " + "x".repeat(40), "c9"),
            tool("c9", "lookup", "y".repeat(200))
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
            messages.add(tool(id, "lookup", "y".repeat(200)));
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
