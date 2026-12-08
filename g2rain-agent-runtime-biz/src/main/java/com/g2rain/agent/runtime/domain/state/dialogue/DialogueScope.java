package com.g2rain.agent.runtime.domain.state.dialogue;

import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;

/**
 * 历史对话检索范围。
 *
 * @author alpha
 * @since 2026/12/8
 */
public enum DialogueScope {

    /**
     * 当前会话。缺省范围。
     */
    CONVERSATION,

    /**
     * 当前用户的全部会话。
     */
    MINE;

    /**
     * 解析范围；空白按本会话。无法识别时为 {@code null}。
     *
     * @param raw 模型传入的范围
     * @return 范围；无法识别时为 {@code null}
     */
    public static @Nullable DialogueScope parse(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return CONVERSATION;
        }
        try {
            return valueOf(raw.trim());
        } catch (IllegalArgumentException _) {
            return null;
        }
    }
}
