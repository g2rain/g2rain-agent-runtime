package com.g2rain.agent.runtime.enums;

/**
 * 定时执行被跳过的原因。
 *
 * @author alpha
 * @since 2026/12/12
 */
public enum ScheduleSkipReason {

    /**
     * 同任务上次执行尚未结束
     */
    OVERLAP,

    /**
     * 错过执行时间且超出补跑宽限
     */
    MISSED
}
