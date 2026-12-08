package com.g2rain.agent.runtime.domain.state.dialogue;

import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;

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
     * 从 Redis 会话 state 哈希读取；字段缺失或时间不是整数时视为没有摘要。
     *
     * @param hash 会话 state 哈希
     * @return 摘要；没有时为 {@code null}
     */
    public static @Nullable DialogueSummary read(Map<String, String> hash) {
        String text = hash.get(FIELD_TEXT);
        String until = hash.get(FIELD_UNTIL_MS);
        String messageId = hash.get(FIELD_UNTIL_MESSAGE_ID);
        if (Strings.isBlank(text) || Strings.isBlank(until) || Strings.isBlank(messageId)) {
            return null;
        }
        try {
            return new DialogueSummary(text, Long.parseLong(until), messageId);
        } catch (NumberFormatException _) {
            return null;
        }
    }
}
