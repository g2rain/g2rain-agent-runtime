package com.g2rain.agent.runtime.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 异步媒体生成记录表修改入参
 * 只传要修改的字段，未传的字段不修改。
 * 表名: media_generation
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@Schema(description = "异步媒体生成记录表修改入参")
public class MediaGenerationEditDto {

    /**
     * 主键标识
     */
    @NotNull
    @Schema(description = "主键标识", requiredMode = Schema.RequiredMode.REQUIRED)
    private Long id;

    /**
     * 机构标识
     */
    @Schema(description = "机构标识")
    private Long organId;

    /**
     * 用户标识
     */
    @Schema(description = "用户标识")
    private Long userId;

    /**
     * 所属会话
     */
    @Size(max = 64)
    @Schema(description = "所属会话", maxLength = 64)
    private String conversationId;

    /**
     * 本轮追踪号
     */
    @Size(max = 64)
    @Schema(description = "本轮追踪号", maxLength = 64)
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
    @Size(max = 128)
    @Schema(description = "厂商任务 ID", maxLength = 128)
    private String providerTaskId;

    /**
     * 状态[GENERATING:生成中, READY:已完成, FAILED:失败]
     */
    @Size(max = 32)
    @Schema(description = "状态[GENERATING:生成中, READY:已完成, FAILED:失败]", maxLength = 32)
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
    @Schema(description = "超时时间")
    private LocalDateTime deadline;
}
