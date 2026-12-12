package com.g2rain.agent.runtime.dao.po;

import com.g2rain.common.model.BasePo;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.time.LocalDate;

/**
 * 定时任务表返回Po
 * 关联表名: schedule_task
 * 功能：封装实体数据，继承BasePo复用基础字段逻辑
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class ScheduleTaskPo extends BasePo {

    /**
     * 机构标识
     */
    private Long organId;

    /**
     * 创建者用户标识（身份锚点）
     */
    private Long userId;

    /**
     * 创建者通行证标识（身份锚点）
     */
    private Long passportId;

    /**
     * 创建时的应用编码（身份锚点）
     */
    private String applicationCode;

    /**
     * 创建时的语言（身份锚点）
     */
    private String acceptLanguage;

    /**
     * 执行时区（IANA，取自浏览器）
     */
    private String timeZone;

    /**
     * 执行的数字员工
     */
    private Long agentId;

    /**
     * 任务名称
     */
    private String taskName;

    /**
     * 调度类型[ONCE:仅一次, CRON:周期]
     */
    private String scheduleType;

    /**
     * CRON 表达式（前端由周期选项转换）
     */
    private String cronExpr;

    /**
     * ONCE 的执行时间
     */
    private LocalDateTime runAt;

    /**
     * 状态[ACTIVE:启用, PAUSED:暂停, ENDED:结束]
     */
    private String status;

    /**
     * 自动暂停原因（错误码）
     */
    private String pauseReason;

    /**
     * 下次执行时间（展示用）
     */
    private LocalDateTime nextFireAt;

    /**
     * 最近执行时间（展示用）
     */
    private LocalDateTime lastFireAt;

    /**
     * 累计执行次数（展示用）
     */
    private Integer runCount;

    /**
     * 每次执行发给数字员工的内容
     */
    private String prompt;

    /**
     * 通知渠道列表（第一期不使用）
     */
    private String notifyChannels;

    /**
     * 删除标识[0:未删除, 1:已删除]
     */
    private Boolean deleteFlag;
}