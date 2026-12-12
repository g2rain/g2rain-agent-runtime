package com.g2rain.agent.runtime.dto;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import com.g2rain.common.model.BaseSelectListDto;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.time.LocalDate;

/**
 * 定时任务执行记录表查询入参DTO
 * 用于ScheduleRunDao.selectList方法的条件筛选
 * 表名: schedule_run
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Schema(description = "定时任务执行记录表查询入参 DTO")
public class ScheduleRunSelectDto extends BaseSelectListDto {

    /**
     * 机构标识
     */
    @Schema(description = "机构标识")
    private Long organId;

    /**
     * 定时任务标识（schedule_task.id）
     */
    @Schema(description = "定时任务标识（schedule_task.id）")
    private Long taskId;

    /**
     * 计划执行时间
     */
    @Schema(description = "计划执行时间")
    private LocalDateTime fireAt;

    /**
     * 状态[RUNNING:执行中, DONE:完成, WAITING:待确认, FAILED:失败, SKIPPED:跳过]
     */
    @Schema(description = "状态[RUNNING:执行中, DONE:完成, WAITING:待确认, FAILED:失败, SKIPPED:跳过]")
    private String status;

    /**
     * 本次执行的会话
     */
    @Schema(description = "本次执行的会话")
    private String conversationId;

    /**
     * 本次执行的追踪号
     */
    @Schema(description = "本次执行的追踪号")
    private String traceId;

    /**
     * 开始时间
     */
    @Schema(description = "开始时间")
    private LocalDateTime startedAt;

    /**
     * 结束时间
     */
    @Schema(description = "结束时间")
    private LocalDateTime endedAt;

    /**
     * 失败错误码
     */
    @Schema(description = "失败错误码")
    private String errorCode;

    /**
     * 跳过原因
     */
    @Schema(description = "跳过原因")
    private String skipReason;

    /**
     * 已读标识[0:未读, 1:已读]
     */
    @Schema(description = "已读标识[0:未读, 1:已读]")
    private Byte readFlag;
}