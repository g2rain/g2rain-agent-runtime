package com.g2rain.agent.runtime.vo;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import com.g2rain.common.model.BaseVo;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.time.LocalDate;
import com.g2rain.common.json.ConditionalJsonIgnore;
import com.g2rain.common.json.AdminCompanyCondition;

/**
 * 定时任务表返回VO
 * 关联表名: schedule_task
 * 功能：封装接口返回数据，继承BaseVo复用基础字段逻辑，隔离数据库实体与前端展示层
 *
 * @author G2rain Generator
 */
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Schema(description = "定时任务表 VO")
public class ScheduleTaskVo extends BaseVo {

    /**
     * 机构标识
     */
    @Schema(description = "机构标识")
    private Long organId;

    /**
     * 创建者用户标识（身份锚点）
     */
    @Schema(description = "创建者用户标识（身份锚点）")
    private Long userId;

    /**
     * 创建者通行证标识（身份锚点）
     */
    @Schema(description = "创建者通行证标识（身份锚点）")
    private Long passportId;

    /**
     * 创建时的应用编码（身份锚点）
     */
    @Schema(description = "创建时的应用编码（身份锚点）")
    private String applicationCode;

    /**
     * 创建时的语言（身份锚点）
     */
    @Schema(description = "创建时的语言（身份锚点）")
    private String acceptLanguage;

    /**
     * 执行时区（IANA，取自浏览器）
     */
    @Schema(description = "执行时区（IANA，取自浏览器）")
    private String timeZone;

    /**
     * 执行的数字员工
     */
    @Schema(description = "执行的数字员工")
    private Long agentId;

    /**
     * 任务名称
     */
    @Schema(description = "任务名称")
    private String taskName;

    /**
     * 调度类型[ONCE:仅一次, CRON:周期]
     */
    @Schema(description = "调度类型[ONCE:仅一次, CRON:周期]")
    private String scheduleType;

    /**
     * CRON 表达式（前端由周期选项转换）
     */
    @Schema(description = "CRON 表达式（前端由周期选项转换）")
    private String cronExpr;

    /**
     * ONCE 的执行时间
     */
    @Schema(description = "ONCE 的执行时间")
    private LocalDateTime runAt;

    /**
     * 状态[ACTIVE:启用, PAUSED:暂停, ENDED:结束]
     */
    @Schema(description = "状态[ACTIVE:启用, PAUSED:暂停, ENDED:结束]")
    private String status;

    /**
     * 自动暂停原因（错误码）
     */
    @Schema(description = "自动暂停原因（错误码）")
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
    @Schema(description = "累计执行次数（展示用）")
    private Integer runCount;

    /**
     * 每次执行发给数字员工的内容
     */
    @Schema(description = "每次执行发给数字员工的内容")
    private String prompt;

    /**
     * 通知渠道列表（第一期不使用）
     */
    @Schema(description = "通知渠道列表（第一期不使用）")
    private String notifyChannels;

    /**
     * 删除标识[0:未删除, 1:已删除]
     */
    @Schema(description = "删除标识（0 未删除，1 已删除）", example = "false")
    @ConditionalJsonIgnore(adminCompany = AdminCompanyCondition.TRUE)
    private Boolean deleteFlag;
}