package com.g2rain.agent.runtime.domain.state.dialogue;

import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.Map;
import java.util.Objects;

/**
 * 会话滚动摘要：覆盖到摘要边界为止的对话，边界之后仍保留原文。
 *
 * @param text           摘要正文
 * @param untilMs        摘要边界：覆盖到的最后一条消息的创建时间
 * @param untilMessageId 摘要边界：覆盖到的最后一条消息
 * @author alpha
 * @since 2026/12/8
 */
public record DialogueSummary(String text, long untilMs, String untilMessageId) {

    /**
     * Redis 会话 state 哈希中的摘要正文。
     */
    public static final String FIELD_TEXT = "summary";

    /**
     * Redis 会话 state 哈希中的摘要边界时间。
     */
    public static final String FIELD_UNTIL_MS = "summaryUntilMs";

    /**
     * Redis 会话 state 哈希中的摘要边界消息。
     */
    public static final String FIELD_UNTIL_MESSAGE_ID = "summaryUntilMessageId";

    /**
     * 与 {@link com.g2rain.agent.runtime.engine.state.HashCodec} 相同的 JSON 编解码。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 消息是否落在摘要边界之内（含边界那条）；边界之后的原文不在此列。
     *
     * @param message 待判断的交互历史消息
     * @return 在边界之内为 {@code true}
     */
    public boolean covers(DialogueMessage message) {
        if (message.getCreatedAt() > untilMs) {
            return false;
        }
        if (message.getCreatedAt() < untilMs) {
            return true;
        }
        String messageId = message.getMessageId();
        return Objects.isNull(messageId) || messageId.compareTo(untilMessageId) <= 0;
    }

    /**
     * 从库表三列组装；任一缺失则视为没有摘要。
     *
     * @param text           摘要正文
     * @param untilMs        摘要边界时间
     * @param untilMessageId 摘要边界消息
     * @return 摘要；不完整时为 {@code null}
     */
    public static @Nullable DialogueSummary from(@Nullable String text, @Nullable Long untilMs,
                                                  @Nullable String untilMessageId) {
        if (Strings.isBlank(text) || Objects.isNull(untilMs) || Strings.isBlank(untilMessageId)) {
            return null;
        }
        return new DialogueSummary(text, untilMs, untilMessageId);
    }

    /**
     * 摘要三字段 → state Hash：值按 JSON 编码（字符串带引号、数字为数字文本）。
     *
     * @return field → JSON 文本
     */
    public Map<String, String> toHash() {
        // 字符串必须经 JsonNode 再 obj2str，否则 JsonCodec 对 String 原样返回、不带引号
        return Map.of(
            FIELD_TEXT, JSON.obj2str(JsonNodeFactory.instance.stringNode(text)),
            FIELD_UNTIL_MS, JSON.obj2str(untilMs),
            FIELD_UNTIL_MESSAGE_ID, JSON.obj2str(JsonNodeFactory.instance.stringNode(untilMessageId)));
    }

    /**
     * 从 Redis 会话 state 哈希读取；字段缺失或无法按 JSON 解码时视为没有摘要。
     *
     * @param hash 会话 state 哈希
     * @return 摘要；没有时为 {@code null}
     */
    public static @Nullable DialogueSummary read(Map<String, String> hash) {
        String textRaw = hash.get(FIELD_TEXT);
        String untilRaw = hash.get(FIELD_UNTIL_MS);
        String messageIdRaw = hash.get(FIELD_UNTIL_MESSAGE_ID);
        if (Strings.isBlank(textRaw) || Strings.isBlank(untilRaw) || Strings.isBlank(messageIdRaw)) {
            return null;
        }
        try {
            String text = JSON.str2obj(textRaw, String.class);
            Long until = JSON.str2obj(untilRaw, Long.class);
            String messageId = JSON.str2obj(messageIdRaw, String.class);
            // 解码后仍缺正文、边界时间或消息 id：当作没有摘要
            if (Strings.isBlank(text) || Objects.isNull(until) || Strings.isBlank(messageId)) {
                return null;
            }
            return new DialogueSummary(text, until, messageId);
        } catch (JacksonException _) {
            // JSON 非法或类型对不上：当作没有摘要
            return null;
        }
    }
}
