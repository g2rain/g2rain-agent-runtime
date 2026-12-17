package com.g2rain.agent.runtime.spi;

/**
 * 异步生成附件的状态（读出时按 {@code media_generation} 回填；消息里不持久化）。
 *
 * @author alpha
 * @since 2026/12/17
 */
public enum AttachmentStatus {

    /**
     * 生成中：厂商任务尚未完成。
     */
    GENERATING,

    /**
     * 已完成：已写入文件库，{@code fileId} 可用。
     */
    READY,

    /**
     * 失败：厂商失败或超过截止时间。
     */
    FAILED
}
