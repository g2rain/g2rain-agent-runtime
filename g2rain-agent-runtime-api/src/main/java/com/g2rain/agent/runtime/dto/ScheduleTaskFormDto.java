package com.g2rain.agent.runtime.dto;

import com.g2rain.agent.runtime.enums.ScheduleType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import java.time.LocalDateTime;

/**
 * 定时任务创建 / 修改表单。
 * <p>
 * 身份锚点不由前端传入，服务端从当前上下文写入；调度互斥字段在服务端按类型置空。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
@Setter
@Getter
@NoArgsConstructor
@Schema(name = "ScheduleTaskFormDto", description = "定时任务创建或修改表单")
public class ScheduleTaskFormDto {

    /**
     * 执行的数字员工
     */
    @NotNull
    @Schema(description = "执行的数字员工")
    private Long agentId;

    /**
     * 任务名称
     */
    @NotBlank
    @Size(max = 128)
    @Schema(description = "任务名称")
    private String taskName;

    /**
     * 每次执行发给数字员工的内容
     */
    @NotBlank
    @Schema(description = "每次执行发给数字员工的内容")
    private String prompt;

    /**
     * 调度类型
     */
    @NotNull
    @Schema(description = "调度类型")
    private ScheduleType scheduleType;

    /**
     * CRON 表达式；仅 CRON 必填
     */
    @Size(max = 64)
    @Nullable
    @Schema(description = "CRON 表达式（秒在首位）；仅周期任务填写")
    private String cronExpr;

    /**
     * ONCE 执行时间；用户在 timeZone 下的本地时间
     */
    @Nullable
    @Schema(description = "仅一次的执行时间；按 timeZone 理解的本地时间")
    private LocalDateTime runAt;

    /**
     * 执行时区（IANA）
     */
    @NotBlank
    @Size(max = 64)
    @Schema(description = "执行时区（IANA）")
    private String timeZone;
}
