package com.g2rain.agent.runtime.engine.memory;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.po.ChatConversationPo;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.engine.state.repo.ConversationRepository;
import com.g2rain.agent.runtime.engine.store.StateStore;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import com.g2rain.model.nexus.enums.MessageRole;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 滚动摘要：未超阈值不调模型；切在完整轮次上；失败、空摘要、超长和版本冲突都不写。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DialogueSummarizerTest {

    private ModelGateway gateway;

    private ConversationRepository conversations;

    private StateStore store;

    private RuntimeProperties properties;

    private DialogueSummarizer summarizer;

    @BeforeEach
    void setUp() {
        gateway = mock(ModelGateway.class);
        conversations = mock(ConversationRepository.class);
        store = mock(StateStore.class);
        properties = new RuntimeProperties();
        properties.getState().setDialogueKeepTurns(2);
        properties.getState().setDialogueSummaryMaxTokens(1000);
        summarizer = new DialogueSummarizer(gateway, conversations, store, new TokenMeter(properties), properties,
            new PromptClock());
    }

    @Test
    void belowThreshold_doesNotCallModel() {
        properties.getState().setDialogueSummaryTriggerTokens(100000);

        summarizer.summarize(job(turns(2), prior()));

        verify(gateway, never()).chat(any(), any(), any());
        verify(conversations, never()).updateSummary(any(), any(int.class), any(), any(long.class), any());
    }

    @Test
    void cut_alignsToCompleteTurns_andPassesPrior() {
        properties.getState().setDialogueSummaryTriggerTokens(1);
        when(gateway.chat(eq(ModelUse.DIALOGUE_SUMMARY), any(), any())).thenReturn(response("摘要正文"));
        ChatConversationPo row = new ChatConversationPo();
        row.setVersion(3);
        when(conversations.selectForSummary("c1")).thenReturn(row);
        when(conversations.updateSummary(eq("c1"), eq(3), eq("摘要正文"), eq(21L), eq("a2"))).thenReturn(1);
        List<DialogueMessage> messages = new ArrayList<>(turns(4));
        messages.add(message("mid", DialogueRole.AGENT, "中间", 15, "node-1"));
        messages.add(message("u5", DialogueRole.USER, "用户五", 50, null));

        summarizer.summarize(job(messages, prior()));

        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(gateway).chat(eq(ModelUse.DIALOGUE_SUMMARY), eq("dialogue-model"), captor.capture());
        String prompt = userPrompt(captor.getValue());
        assertTrue(prompt.contains("旧摘要"));
        assertTrue(prompt.contains("用户一"));
        assertTrue(prompt.contains("回复二"));
        assertTrue(prompt.contains("用户三"));
        assertTrue(prompt.contains("回复三"));
        assertFalse(prompt.contains("用户四"));
        assertFalse(prompt.contains("用户五"));
        assertFalse(prompt.contains("中间"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> fields = ArgumentCaptor.forClass(Map.class);
        verify(store).hSet(any(), fields.capture());
        assertThat(fields.getValue()).isEqualTo(new DialogueSummary("摘要正文", 21L, "a2").toHash());
    }

    @Test
    void modelFailure_doesNotWrite() {
        properties.getState().setDialogueSummaryTriggerTokens(1);
        when(gateway.chat(any(), any(), any())).thenThrow(new IllegalStateException("down"));

        summarizer.summarize(job(turns(4), prior()));

        verify(conversations, never()).updateSummary(any(), any(int.class), any(), any(long.class), any());
        verify(store, never()).hSet(any(), any(Map.class));
    }

    @Test
    void emptySummary_doesNotWrite() {
        properties.getState().setDialogueSummaryTriggerTokens(1);
        when(gateway.chat(any(), any(), any())).thenReturn(response("   "));

        summarizer.summarize(job(turns(4), prior()));

        verify(conversations, never()).updateSummary(any(), any(int.class), any(), any(long.class), any());
    }

    @Test
    void versionConflict_doesNotWriteRedis() {
        properties.getState().setDialogueSummaryTriggerTokens(1);
        when(gateway.chat(any(), any(), any())).thenReturn(response("摘要正文"));
        ChatConversationPo row = new ChatConversationPo();
        row.setVersion(3);
        when(conversations.selectForSummary("c1")).thenReturn(row);
        when(conversations.updateSummary(any(), any(int.class), any(), any(long.class), any())).thenReturn(0);

        summarizer.summarize(job(turns(4), prior()));

        verify(store, never()).hSet(any(), any(Map.class));
    }

    @Test
    void tooLong_countsAsFailure() {
        properties.getState().setDialogueSummaryTriggerTokens(1);
        properties.getState().setDialogueSummaryMaxTokens(1);
        when(gateway.chat(any(), any(), any())).thenReturn(response("这是一段明显超过一个 token 的摘要正文"));

        summarizer.summarize(job(turns(4), prior()));

        verify(conversations, never()).updateSummary(any(), any(int.class), any(), any(long.class), any());
        verify(store, never()).hSet(any(), any(Map.class));
    }

    @Test
    void openMessages_keepsUserWithNodeId_andSkipsAgentWithNodeId() {
        properties.getState().setDialogueSummaryTriggerTokens(1);
        when(gateway.chat(eq(ModelUse.DIALOGUE_SUMMARY), any(), any())).thenReturn(response("摘要正文"));
        ChatConversationPo row = new ChatConversationPo();
        row.setVersion(3);
        when(conversations.selectForSummary("c1")).thenReturn(row);
        when(conversations.updateSummary(eq("c1"), eq(3), eq("摘要正文"), eq(21L), eq("a2"))).thenReturn(1);
        List<DialogueMessage> messages = new ArrayList<>();
        messages.add(message("u1", DialogueRole.USER, "用户一", 10, null));
        messages.add(message("a1", DialogueRole.AGENT, "回复一", 11, null));
        messages.add(message("u2", DialogueRole.USER, "用户二", 20, null));
        messages.add(message("a2", DialogueRole.AGENT, "回复二", 21, null));
        messages.add(message("u3", DialogueRole.USER, "追问回答", 30, "ask-node"));
        messages.add(message("mid", DialogueRole.AGENT, "节点中间", 30, "ask-node"));
        messages.add(message("a3", DialogueRole.AGENT, "最终回复", 31, null));
        messages.add(message("u4", DialogueRole.USER, "用户四", 40, null));
        messages.add(message("a4", DialogueRole.AGENT, "回复四", 41, null));

        summarizer.summarize(job(messages, prior()));

        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(gateway).chat(eq(ModelUse.DIALOGUE_SUMMARY), eq("dialogue-model"), captor.capture());
        String prompt = userPrompt(captor.getValue());
        assertTrue(prompt.contains("追问回答"));
        assertTrue(prompt.contains("最终回复"));
        assertFalse(prompt.contains("节点中间"));
        assertFalse(prompt.contains("用户四"));
    }

    private static DialogueSummarizer.SummaryJob job(List<DialogueMessage> messages, DialogueSummary prior) {
        return new DialogueSummarizer.SummaryJob("1", "c1", messages, prior, "zh-CN", "dialogue-model",
            ZoneId.systemDefault());
    }

    private static DialogueSummary prior() {
        return new DialogueSummary("旧摘要", 0, "0");
    }

    /**
     * 第 n 轮：用户消息时间 {@code n * 10}，回复时间 {@code n * 10 + 1}。
     */
    private static List<DialogueMessage> turns(int count) {
        List<DialogueMessage> messages = new ArrayList<>();
        String[] users = {"用户一", "用户二", "用户三", "用户四"};
        String[] replies = {"回复一", "回复二", "回复三", "回复四"};
        for (int i = 0; i < count; i++) {
            int turn = i + 1;
            messages.add(message("u" + turn, DialogueRole.USER, users[i], turn * 10L, null));
            messages.add(message("a" + turn, DialogueRole.AGENT, replies[i], turn * 10L + 1, null));
        }
        return messages;
    }

    private static DialogueMessage message(String id, DialogueRole role, String text, long createdAt, String nodeId) {
        DialogueMessage message = new DialogueMessage();
        message.setMessageId(id);
        message.setRole(role);
        message.setText(text);
        message.setCreatedAt(createdAt);
        message.setNodeId(nodeId);
        return message;
    }

    private static ChatCompletionResponse response(String content) {
        ChatMessage message = new ChatMessage();
        message.setRole(MessageRole.ASSISTANT);
        message.setContent(content);
        ChatCompletionChoice choice = new ChatCompletionChoice();
        choice.setMessage(message);
        ChatCompletionResponse response = new ChatCompletionResponse();
        response.setChoices(List.of(choice));
        return response;
    }

    private static String userPrompt(ChatCompletionRequest request) {
        StringBuilder prompt = new StringBuilder();
        for (ChatMessage message : request.getMessages()) {
            if (message.getRole() == MessageRole.USER) {
                prompt.append(message.getContent());
            }
        }
        return prompt.toString();
    }
}
