package com.g2rain.agent.runtime.dao.po;

import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * 历史对话检索的一行原文。
 *
 * @author alpha
 * @since 2026/12/8
 */
@Getter
@Setter
public class DialogueHit {

    /**
     * 消息 id。
     */
    private String messageId;

    /**
     * 所属会话。
     */
    private String conversationId;

    /**
     * 会话标题。
     */
    private @Nullable String title;

    /**
     * 发言角色。
     */
    private String role;

    /**
     * 消息正文。
     */
    private @Nullable String content;

    /**
     * 附件 JSON；无附件时为空。
     */
    private @Nullable String attachments;

    /**
     * 创建时间，毫秒。
     */
    private Long createdAtMs;
}
