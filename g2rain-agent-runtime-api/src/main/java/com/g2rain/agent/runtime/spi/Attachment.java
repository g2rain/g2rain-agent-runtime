package com.g2rain.agent.runtime.spi;

import org.jspecify.annotations.Nullable;

/**
 * 本轮回复或用户消息的附件。
 *
 * @param type         附件类型
 * @param title        标题（用户附件填文件名）
 * @param content      正文（用户图片/视频附件填描述；表格等为结构化正文）
 * @param fileId       文件库 ID；非文件类附件为空；异步生成完成前可空
 * @param generationId 指向 {@code media_generation.id}；仅异步生成附件有值，消息里只存此字段
 * @param status       生成状态；不持久化，读出时按 {@code generationId} 从 {@code media_generation} 回填
 * @author alpha
 * @since 2026/11/24
 */
public record Attachment(AttachmentType type, String title, String content, @Nullable Long fileId,
                         @Nullable Long generationId, @Nullable AttachmentStatus status) {

    /**
     * 无文件 ID、无生成记录的附件（报告、表格等）。
     *
     * @param type    附件类型
     * @param title   标题
     * @param content 正文
     */
    public Attachment(AttachmentType type, String title, String content) {
        this(type, title, content, null, null, null);
    }

    /**
     * 有文件 ID、无生成记录的附件（用户上传或同步生成的图片等）。
     *
     * @param type    附件类型
     * @param title   标题
     * @param content 正文
     * @param fileId  文件库 ID；可空
     */
    public Attachment(AttachmentType type, String title, String content, @Nullable Long fileId) {
        this(type, title, content, fileId, null, null);
    }
}
