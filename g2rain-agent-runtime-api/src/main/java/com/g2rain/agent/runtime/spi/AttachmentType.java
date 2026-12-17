package com.g2rain.agent.runtime.spi;

/**
 * 回复附件类型。
 *
 * @author alpha
 * @since 2026/11/24
 */
public enum AttachmentType {

    /**
     * Markdown 报告，可含图表块。
     */
    REPORT,

    /**
     * 由证据渲染的表格。{@code content} 为 {@code {columns, rows, total}}：
     * {@code columns} 为列名，{@code rows} 为单元格文本，{@code total} 为截断前的真实行数。
     */
    TABLE,

    /**
     * 用户上传或生成的图片；{@code fileId} 指向文件库，{@code content} 为画面描述。
     */
    IMAGE,

    /**
     * 用户上传或生成的视频；{@code fileId} 指向文件库，{@code content} 为画面描述。
     */
    VIDEO
}
