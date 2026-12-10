package com.g2rain.agent.runtime.dto;

import com.g2rain.common.model.BaseSelectListDto;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 任务实例表查询入参DTO
 * 用于TaskInstanceDao.selectList方法的条件筛选
 * 表名: task_instance
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Schema(description = "任务实例表查询入参 DTO")
public class TaskInstanceSelectDto extends BaseSelectListDto {

    /**
     * 机构标识
     */
    @Schema(description = "机构标识")
    private Long organId;

    /**
     * 所属会话
     */
    @Schema(description = "所属会话")
    private String conversationId;

    /**
     * 任务业务标识
     */
    @Schema(description = "任务业务标识")
    private String taskId;

    /**
     * 绑定的 Agent 主键
     */
    @Schema(description = "绑定的 Agent 主键")
    private Long agentId;

    /**
     * 任务目标摘要
     */
    @Schema(description = "任务目标摘要")
    private String goalSummary;

    /**
     * 触发开任务的消息标识
     */
    @Schema(description = "触发开任务的消息标识")
    private String sourceMessageId;

    /**
     * 多任务筛选（IN）
     */
    @Schema(description = "多任务筛选")
    private List<String> taskIds;

    /**
     * 多触发消息筛选（IN）
     */
    @Schema(description = "多触发消息筛选")
    private List<String> sourceMessageIds;

    /**
     * 任务状态[RUNNING, SUSPENDED, SUCCEEDED, FAILED, CANCELLED]
     */
    @Schema(description = "任务状态[RUNNING, SUSPENDED, SUCCEEDED, FAILED, CANCELLED]")
    private String status;

    /**
     * 多状态筛选（IN）
     */
    @Schema(description = "多状态筛选")
    private List<String> statuses;

    /**
     * 开始时间起（含）
     */
    @Schema(description = "开始时间起")
    private LocalDateTime startedFrom;

    /**
     * 开始时间止（不含）
     */
    @Schema(description = "开始时间止")
    private LocalDateTime startedTo;

    /**
     * 当前节点
     */
    @Schema(description = "当前节点")
    private String currentNodeId;

    /**
     * 终态对外文案
     */
    @Schema(description = "终态对外文案")
    private String finalMessage;

    /**
     * 开始时间
     */
    @Schema(description = "开始时间")
    private LocalDateTime startedTime;

    /**
     * 最近一次挂起时间
     */
    @Schema(description = "最近一次挂起时间")
    private LocalDateTime suspendedTime;

    /**
     * 结束时间
     */
    @Schema(description = "结束时间")
    private LocalDateTime finishedTime;

    /**
     * 开任务入站追踪号
     */
    @Schema(description = "开任务入站追踪号")
    private String traceId;

    /**
     * 本轮栅栏版本，落库按此单调推进
     */
    @Schema(description = "本轮栅栏版本，落库按此单调推进")
    private Long stateVersion;

    /**
     * 开任务时锁定的动作语义版本标记（技能键 → 版本标记）
     */
    @Schema(description = "开任务时锁定的动作语义版本标记（技能键 → 版本标记）")
    private String specPins;

    /**
     * 开任务时指定的技能修订
     */
    @Schema(description = "开任务时指定的技能修订")
    private Long skillRevisionId;

    /**
     * 任务级共享值
     */
    @Schema(description = "任务级共享值")
    private String shared;

    /**
     * 前情
     */
    @Schema(description = "前情")
    private String prior;

    /**
     * 结束时的任务记录
     */
    @Schema(description = "结束时的任务记录")
    private String taskRecord;
}
