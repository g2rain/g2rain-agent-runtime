package com.g2rain.agent.runtime.enums;

/**
 * 定时任务状态。
 *
 * @author alpha
 * @since 2026/12/12
 */
public enum ScheduleTaskStatus {

    /**
     * 启用，到点会触发执行
     */
    ACTIVE,

    /**
     * 暂停，不触发执行
     */
    PAUSED,

    /**
     * 结束（如 ONCE 已执行）
     */
    ENDED
}
