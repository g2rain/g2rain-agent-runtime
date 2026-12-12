package com.g2rain.agent.runtime.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 定时任务执行记录表新增入参
 * 表名: schedule_run
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@Schema(description = "定时任务执行记录表新增入参")
public class ScheduleRunAddDto {

    /**
     * 机构标识
     */
    @NotNull
    @Schema(description = "机构标识", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long organId;

    /**
     * 定时任务标识（schedule_task.id）
     */
    @NotNull
    @Schema(description = "定时任务标识（schedule_task.id）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long taskId;

    /**
     * 计划执行时间
     */
    @NotNull
    @Schema(description = "计划执行时间", requiredMode = Schema.RequiredMode.REQUIRED)
    private LocalDateTime fireAt;

    /**
     * 状态[RUNNING:执行中, DONE:完成, WAITING:待确认, FAILED:失败, SKIPPED:跳过]
     */
    @NotBlank
    @Size(max = 16)
    @Schema(description = "状态[RUNNING:执行中, DONE:完成, WAITING:待确认, FAILED:失败, SKIPPED:跳过]", maxLength = 16, requiredMode = Schema.RequiredMode.REQUIRED)
    private String status;

    /**
     * 本次执行的会话
     */
    @Size(max = 64)
    @Schema(description = "本次执行的会话", maxLength = 64)
    private String conversationId;

    /**
     * 本次执行的追踪号
     */
    @Size(max = 64)
    @Schema(description = "本次执行的追踪号", maxLength = 64)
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
    @Size(max = 64)
    @Schema(description = "失败错误码", maxLength = 64)
    private String errorCode;

    /**
     * 跳过原因
     */
    @Size(max = 64)
    @Schema(description = "跳过原因", maxLength = 64)
    private String skipReason;

    /**
     * 已读标识[0:未读, 1:已读]
     */
    @NotNull
    @Schema(description = "已读标识[0:未读, 1:已读]", requiredMode = Schema.RequiredMode.REQUIRED)
    private Byte readFlag;
}
