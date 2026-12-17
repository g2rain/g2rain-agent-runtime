package com.g2rain.agent.runtime.vo;

import com.g2rain.common.json.AdminCompanyCondition;
import com.g2rain.common.json.ConditionalJsonIgnore;
import com.g2rain.common.model.BaseVo;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 异步媒体生成记录表返回VO
 * 关联表名: media_generation
 * 功能：封装接口返回数据，继承BaseVo复用基础字段逻辑，隔离数据库实体与前端展示层
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Schema(description = "异步媒体生成记录表 VO")
public class MediaGenerationVo extends BaseVo {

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
    @Schema(description = "所属会话")
    private String conversationId;

    /**
     * 本轮追踪号
     */
    @Schema(description = "本轮追踪号")
    private String traceId;

    /**
     * 生成所用模型；未指定时为空
     */
    @Schema(description = "生成所用模型；未指定时为空")
    private String model;

    /**
     * 厂商任务 ID
     */
    @Schema(description = "厂商任务 ID")
    private String providerTaskId;

    /**
     * 状态[GENERATING:生成中, READY:已完成, FAILED:失败]
     */
    @Schema(description = "状态[GENERATING:生成中, READY:已完成, FAILED:失败]")
    private String status;

    /**
     * 完成后写入的文件库 ID
     */
    @Schema(description = "完成后写入的文件库 ID")
    private Long fileId;

    /**
     * 错误码
     */
    @Schema(description = "错误码")
    private String errorCode;

    /**
     * 超时时间
     */
    @Schema(description = "超时时间")
    private LocalDateTime deadline;

    /**
     * 删除标识[0:未删除, 1:已删除]
     */
    @Schema(description = "删除标识（0 未删除，1 已删除）", example = "false")
    @ConditionalJsonIgnore(adminCompany = AdminCompanyCondition.TRUE)
    private Boolean deleteFlag;
}
