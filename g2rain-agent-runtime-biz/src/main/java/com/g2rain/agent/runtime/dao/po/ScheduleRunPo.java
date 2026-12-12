package com.g2rain.agent.runtime.dao.po;

import com.g2rain.common.model.BasePo;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.time.LocalDate;

/**
 * 定时任务执行记录表返回Po
 * 关联表名: schedule_run
 * 功能：封装实体数据，继承BasePo复用基础字段逻辑
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class ScheduleRunPo extends BasePo {

    /**
     * 机构标识
     */
    private Long organId;

    /**
     * 定时任务标识（schedule_task.id）
     */
    private Long taskId;

    /**
     * 计划执行时间
     */
    private LocalDateTime fireAt;

    /**
     * 状态[RUNNING:执行中, DONE:完成, WAITING:待确认, FAILED:失败, SKIPPED:跳过]
     */
    private String status;

    /**
     * 本次执行的会话
     */
    private String conversationId;

    /**
     * 本次执行的追踪号
     */
    private String traceId;

    /**
     * 开始时间
     */
    private LocalDateTime startedAt;

    /**
     * 结束时间
     */
    private LocalDateTime endedAt;

    /**
     * 失败错误码
     */
    private String errorCode;

    /**
     * 跳过原因
     */
    private String skipReason;

    /**
     * 已读标识[0:未读, 1:已读]
     */
    private Byte readFlag;

    /**
     * 删除标识[0:未删除, 1:已删除]
     */
    private Boolean deleteFlag;
}