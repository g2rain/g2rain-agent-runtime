package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 有摘要时，对话窗口只保留边界之后的消息。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DialogueLogTest {

    @Test
    void window_keepsMessagesAfterBoundary() {
        DialogueMessage before = message("a", DialogueRole.USER, 1, null);
        DialogueMessage boundary = message("b", DialogueRole.AGENT, 2, null);
        DialogueMessage node = message("n", DialogueRole.AGENT, 3, "node-1");
        DialogueMessage after = message("c", DialogueRole.USER, 4, null);
        DialogueLog log = new DialogueLog(List.of(before, boundary, node, after), 60);
        log.remember(new DialogueSummary("旧摘要", 2, "b"));

        assertEquals(List.of("c"), ids(log.window(10)));
        assertEquals("旧摘要", log.summary().text());
    }

    @Test
    void window_sameTime_ordersByMessageId() {
        DialogueMessage first = message("m1", DialogueRole.USER, 5, null);
        DialogueMessage boundary = message("m2", DialogueRole.AGENT, 5, null);
        DialogueMessage later = message("m3", DialogueRole.USER, 5, null);
        DialogueLog log = new DialogueLog(List.of(first, boundary, later), 60);
        log.remember(new DialogueSummary("旧摘要", 5, "m2"));

        assertEquals(List.of("m3"), ids(log.window(10)));
    }

    private static List<String> ids(List<DialogueMessage> messages) {
        return messages.stream().map(DialogueMessage::getMessageId).toList();
    }

    private static DialogueMessage message(String id, DialogueRole role, long createdAt, String nodeId) {
        DialogueMessage message = new DialogueMessage();
        message.setMessageId(id);
        message.setRole(role);
        message.setText(id);
        message.setCreatedAt(createdAt);
        message.setNodeId(nodeId);
        return message;
    }
}
