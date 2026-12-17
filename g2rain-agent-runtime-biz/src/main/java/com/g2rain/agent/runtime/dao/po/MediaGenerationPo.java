package com.g2rain.agent.runtime.dao.po;

import com.g2rain.common.model.BasePo;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 异步媒体生成记录表返回Po
 * 关联表名: media_generation
 * 功能：封装实体数据，继承BasePo复用基础字段逻辑
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class MediaGenerationPo extends BasePo {

    /**
     * 机构标识
     */
    private Long organId;

    /**
     * 用户标识
     */
    private Long userId;

    /**
     * 所属会话
     */
    private String conversationId;

    /**
     * 本轮追踪号
     */
    private String traceId;

    /**
     * 生成所用模型；未指定时为空
     */
    private String model;

    /**
     * 厂商任务 ID
     */
    private String providerTaskId;

    /**
     * 状态[GENERATING:生成中, READY:已完成, FAILED:失败]
     */
    private String status;

    /**
     * 完成后写入的文件库 ID
     */
    private Long fileId;

    /**
     * 错误码
     */
    private String errorCode;

    /**
     * 超时时间
     */
    private LocalDateTime deadline;

    /**
     * 删除标识[0:未删除, 1:已删除]
     */
    private Boolean deleteFlag;
}
