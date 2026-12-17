package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.agent.runtime.spi.AttachmentType;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link StateCodec}：摘要字段与栅栏共存时的装载行为。
 *
 * @author alpha
 * @since 2026/12/10
 */
class StateCodecTest {

    /**
     * 摘要三字段即使是原文，也不应挡住栅栏解析（fence 只读自身字段）。
     */
    @Test
    void fence_withRawSummaryFields_parsesFence() {
        Map<String, String> hash = new LinkedHashMap<>();
        hash.put("userId", "\"u1\"");
        hash.put("version", "3");
        hash.put("updatedAt", "1700000000000");
        hash.put(DialogueSummary.FIELD_TEXT, "用户说「你好」\n下一行");
        hash.put(DialogueSummary.FIELD_UNTIL_MS, "1700000001000");
        hash.put(DialogueSummary.FIELD_UNTIL_MESSAGE_ID, "msg-1");

        ConversationFence fence = StateCodec.fence("c1", hash);

        assertThat(fence.conversationId()).isEqualTo("c1");
        assertThat(fence.userId()).isEqualTo("u1");
        assertThat(fence.version()).isEqualTo(3L);
        assertThat(fence.updatedAt()).isEqualTo(1_700_000_000_000L);
    }

    /** 带 generationId 的附件：Redis / 库列 JSON 都不写 status、fileId。 */
    @Test
    void attachmentsJson_and_message_omitDerivedFields() {
        Attachment attachment = new Attachment(AttachmentType.VIDEO, "clip", "", 900L, 55L, AttachmentStatus.READY);
        String column = StateCodec.attachmentsJson(List.of(attachment));
        assertThat(column).contains("\"generationId\":55");
        assertThat(column).doesNotContain("\"status\"");
        assertThat(column).doesNotContain("\"fileId\"");

        DialogueMessage message = new DialogueMessage(DialogueRole.AGENT, "done");
        message.setAttachments(List.of(attachment));
        String redis = StateCodec.message(message);
        assertThat(redis).contains("\"generationId\":55");
        assertThat(redis).doesNotContain("\"status\"");
        assertThat(redis).doesNotContain("\"fileId\"");
        // 内存里的派生字段仍在，不被序列化副作用清掉
        assertThat(message.getAttachments().getFirst().fileId()).isEqualTo(900L);
        assertThat(message.getAttachments().getFirst().status()).isEqualTo(AttachmentStatus.READY);
    }
}
