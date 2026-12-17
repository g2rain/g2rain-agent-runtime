package com.g2rain.agent.runtime.dto;

import com.g2rain.common.model.BaseDto;
import com.g2rain.common.validation.CreateGroup;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 异步媒体生成记录表查询DTO
 * 表名: media_generation
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Schema(description = "异步媒体生成记录表 DTO")
public class MediaGenerationDto extends BaseDto {

    /**
     * 机构标识
     */
    @NotNull(groups = CreateGroup.class)
    @Schema(description = "机构标识（新增必填）")
    private Long organId;

    /**
     * 用户标识
     */
    @NotNull(groups = CreateGroup.class)
    @Schema(description = "用户标识（新增必填）")
    private Long userId;

    /**
     * 所属会话
     */
    @NotBlank(groups = CreateGroup.class)
    @Size(max = 64)
    @Schema(description = "所属会话（新增必填）", maxLength = 64)
    private String conversationId;

    /**
     * 本轮追踪号
     */
    @NotBlank(groups = CreateGroup.class)
    @Size(max = 64)
    @Schema(description = "本轮追踪号（新增必填）", maxLength = 64)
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
    @NotBlank(groups = CreateGroup.class)
    @Size(max = 128)
    @Schema(description = "厂商任务 ID（新增必填）", maxLength = 128)
    private String providerTaskId;

    /**
     * 状态[GENERATING:生成中, READY:已完成, FAILED:失败]
     */
    @NotBlank(groups = CreateGroup.class)
    @Size(max = 32)
    @Schema(description = "状态[GENERATING:生成中, READY:已完成, FAILED:失败]（新增必填）", maxLength = 32)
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
    @NotNull(groups = CreateGroup.class)
    @Schema(description = "超时时间（新增必填）")
    private LocalDateTime deadline;
}
