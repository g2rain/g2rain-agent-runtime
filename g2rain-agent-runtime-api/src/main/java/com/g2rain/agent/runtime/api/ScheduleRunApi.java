package com.g2rain.agent.runtime.api;

import com.g2rain.agent.runtime.dto.ScheduleRunSelectDto;
import com.g2rain.agent.runtime.vo.ScheduleRunVo;
import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.model.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;


/**
 * 定时任务执行记录表API接口
 * 表名: schedule_run
 *
 * @author G2rain Generator
 */
@Tag(name = "定时任务执行记录表", description = "定时任务执行记录表相关接口")
public interface ScheduleRunApi {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return 数据列表
     */
    @GetExchange("/list")
    @Operation(summary = "查询定时任务执行记录表列表", description = "根据查询条件返回定时任务执行记录表列表")
    Result<List<ScheduleRunVo>> selectList(ScheduleRunSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页数据
     */
    @GetExchange("/page")
    @Operation(summary = "分页查询定时任务执行记录表列表", description = "分页查询定时任务执行记录表列表")
    Result<PageData<ScheduleRunVo>> selectPage(PageSelectListDto<ScheduleRunSelectDto> selectDto);

    /**
     * 某任务的执行记录分页；任务须属于当前用户。
     *
     * @param selectDto 分页入参，query.taskId 必填
     * @return 分页数据
     */
    @GetExchange("/mine")
    @Operation(summary = "我的执行记录", description = "按任务分页查询执行记录；先校验任务属于当前用户")
    Result<PageData<ScheduleRunVo>> mine(PageSelectListDto<ScheduleRunSelectDto> selectDto);

    /**
     * 当前用户全部任务的未读执行记录。
     *
     * @return 未读列表，最多 unread-max 条
     */
    @GetExchange("/unread")
    @Operation(summary = "未读执行记录", description = "当前用户全部任务的未读记录（含跳过），条数受 unread-max 限制")
    Result<List<ScheduleRunVo>> unread();

    /**
     * 标记执行记录已读。
     *
     * @param id 执行记录主键
     * @return 影响行数
     */
    @PostExchange("/{id}/read")
    @Operation(summary = "标记执行记录已读", description = "校验所属任务属于当前用户后置已读")
    Result<Integer> read(@Parameter(description = "执行记录标识") @PathVariable Long id);
}