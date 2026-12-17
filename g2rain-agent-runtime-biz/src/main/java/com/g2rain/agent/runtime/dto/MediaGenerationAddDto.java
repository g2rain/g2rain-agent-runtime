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
 * 异步媒体生成记录表新增入参
 * 表名: media_generation
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@Schema(description = "异步媒体生成记录表新增入参")
public class MediaGenerationAddDto {

    /**
     * 机构标识
     */
    @NotNull
    @Schema(description = "机构标识", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long organId;

    /**
     * 用户标识
     */
    @NotNull
    @Schema(description = "用户标识", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long userId;

    /**
     * 所属会话
     */
    @NotBlank
    @Size(max = 64)
    @Schema(description = "所属会话", maxLength = 64, requiredMode = Schema.RequiredMode.REQUIRED)
    private String conversationId;

    /**
     * 本轮追踪号
     */
    @NotBlank
    @Size(max = 64)
    @Schema(description = "本轮追踪号", maxLength = 64, requiredMode = Schema.RequiredMode.REQUIRED)
    private String traceId;

    /**
     * 生成所用模型；未指定时为空
     */
    @Size(max = 128)
    @Schema(description = "生成所用模型；未指定时为空", maxLength = 128)
    private String model;

    /**
     * 厂商任务 ID
     */
    @NotBlank
    @Size(max = 128)
    @Schema(description = "厂商任务 ID", maxLength = 128, requiredMode = Schema.RequiredMode.REQUIRED)
    private String providerTaskId;

    /**
     * 状态[GENERATING:生成中, READY:已完成, FAILED:失败]
     */
    @NotBlank
    @Size(max = 32)
    @Schema(description = "状态[GENERATING:生成中, READY:已完成, FAILED:失败]", maxLength = 32, requiredMode = Schema.RequiredMode.REQUIRED)
    private String status;

    /**
     * 完成后写入的文件库 ID
     */
    @Schema(description = "完成后写入的文件库 ID")
    private Long fileId;

    /**
     * 错误码
     */
    @Size(max = 64)
    @Schema(description = "错误码", maxLength = 64)
    private String errorCode;

    /**
     * 超时时间
     */
    @NotNull
    @Schema(description = "超时时间", requiredMode = Schema.RequiredMode.REQUIRED)
    private LocalDateTime deadline;
}
