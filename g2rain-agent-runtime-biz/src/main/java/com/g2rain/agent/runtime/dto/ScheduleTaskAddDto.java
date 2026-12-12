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
 * 定时任务表新增入参
 * 表名: schedule_task
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@Schema(description = "定时任务表新增入参")
public class ScheduleTaskAddDto {

    /**
     * 机构标识
     */
    @NotNull
    @Schema(description = "机构标识", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long organId;

    /**
     * 创建者用户标识（身份锚点）
     */
    @NotNull
    @Schema(description = "创建者用户标识（身份锚点）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long userId;

    /**
     * 创建者通行证标识（身份锚点）
     */
    @NotNull
    @Schema(description = "创建者通行证标识（身份锚点）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long passportId;

    /**
     * 创建时的应用编码（身份锚点）
     */
    @NotBlank
    @Size(max = 64)
    @Schema(description = "创建时的应用编码（身份锚点）", maxLength = 64, requiredMode = Schema.RequiredMode.REQUIRED)
    private String applicationCode;

    /**
     * 创建时的语言（身份锚点）
     */
    @Size(max = 32)
    @Schema(description = "创建时的语言（身份锚点）", maxLength = 32)
    private String acceptLanguage;

    /**
     * 执行时区（IANA，取自浏览器）
     */
    @NotBlank
    @Size(max = 64)
    @Schema(description = "执行时区（IANA，取自浏览器）", maxLength = 64, requiredMode = Schema.RequiredMode.REQUIRED)
    private String timeZone;

    /**
     * 执行的数字员工
     */
    @NotNull
    @Schema(description = "执行的数字员工", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long agentId;

    /**
     * 任务名称
     */
    @NotBlank
    @Size(max = 128)
    @Schema(description = "任务名称", maxLength = 128, requiredMode = Schema.RequiredMode.REQUIRED)
    private String taskName;

    /**
     * 调度类型[ONCE:仅一次, CRON:周期]
     */
    @NotBlank
    @Size(max = 16)
    @Schema(description = "调度类型[ONCE:仅一次, CRON:周期]", maxLength = 16, requiredMode = Schema.RequiredMode.REQUIRED)
    private String scheduleType;

    /**
     * CRON 表达式（前端由周期选项转换）
     */
    @Size(max = 64)
    @Schema(description = "CRON 表达式（前端由周期选项转换）", maxLength = 64)
    private String cronExpr;

    /**
     * ONCE 的执行时间
     */
    @Schema(description = "ONCE 的执行时间")
    private LocalDateTime runAt;

    /**
     * 状态[ACTIVE:启用, PAUSED:暂停, ENDED:结束]
     */
    @NotBlank
    @Size(max = 16)
    @Schema(description = "状态[ACTIVE:启用, PAUSED:暂停, ENDED:结束]", maxLength = 16, requiredMode = Schema.RequiredMode.REQUIRED)
    private String status;

    /**
     * 自动暂停原因（错误码）
     */
    @Size(max = 64)
    @Schema(description = "自动暂停原因（错误码）", maxLength = 64)
    private String pauseReason;

    /**
     * 下次执行时间（展示用）
     */
    @Schema(description = "下次执行时间（展示用）")
    private LocalDateTime nextFireAt;

    /**
     * 最近执行时间（展示用）
     */
    @Schema(description = "最近执行时间（展示用）")
    private LocalDateTime lastFireAt;

    /**
     * 累计执行次数（展示用）
     */
    @NotNull
    @Schema(description = "累计执行次数（展示用）", requiredMode = Schema.RequiredMode.REQUIRED)
    private Integer runCount;

    /**
     * 每次执行发给数字员工的内容
     */
    @NotBlank
    @Size(max = 65535)
    @Schema(description = "每次执行发给数字员工的内容", maxLength = 65535, requiredMode = Schema.RequiredMode.REQUIRED)
    private String prompt;

    /**
     * 通知渠道列表（第一期不使用）
     */
    @Size(max = 1073741824)
    @Schema(description = "通知渠道列表（第一期不使用）", maxLength = 1073741824)
    private String notifyChannels;
}
