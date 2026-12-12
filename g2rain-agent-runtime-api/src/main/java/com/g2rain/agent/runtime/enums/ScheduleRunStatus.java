package com.g2rain.agent.runtime.enums;

/**
 * 定时任务单次执行记录状态。
 *
 * @author alpha
 * @since 2026/12/12
 */
public enum ScheduleRunStatus {

    /**
     * 执行中
     */
    RUNNING,

    /**
     * 已完成
     */
    DONE,

    /**
     * 等待用户（追问或核实）
     */
    WAITING,

    /**
     * 失败
     */
    FAILED,

    /**
     * 跳过（错过宽限或重叠）
     */
    SKIPPED
}
