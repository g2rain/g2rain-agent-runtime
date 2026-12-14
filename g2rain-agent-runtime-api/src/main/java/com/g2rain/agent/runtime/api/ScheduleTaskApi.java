package com.g2rain.agent.runtime.api;

import com.g2rain.agent.runtime.dto.ScheduleTaskFormDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskSelectDto;
import com.g2rain.agent.runtime.vo.ScheduleTaskVo;
import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.model.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.DeleteExchange;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;


/**
 * 定时任务表API接口
 * 表名: schedule_task
 *
 * @author G2rain Generator
 */
@Tag(name = "定时任务表", description = "定时任务表相关接口")
public interface ScheduleTaskApi {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return 数据列表
     */
    @GetExchange("/list")
    @Operation(summary = "查询定时任务表列表", description = "根据查询条件返回定时任务表列表")
    Result<List<ScheduleTaskVo>> selectList(ScheduleTaskSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页数据
     */
    @GetExchange("/page")
    @Operation(summary = "分页查询定时任务表列表", description = "分页查询定时任务表列表")
    Result<PageData<ScheduleTaskVo>> selectPage(PageSelectListDto<ScheduleTaskSelectDto> selectDto);

    /**
     * 当前用户的定时任务，按创建时间倒序。
     *
     * @return 任务列表
     */
    @GetExchange("/mine")
    @Operation(summary = "我的定时任务", description = "返回当前用户的定时任务，按创建时间倒序")
    Result<List<ScheduleTaskVo>> mine();

    /**
     * 创建定时任务。
     *
     * @param form 表单
     * @return 新任务主键
     */
    @PostExchange("/create")
    @Operation(summary = "创建定时任务", description = "身份锚点取自当前上下文；创建后同步调度实例")
    Result<Long> create(@RequestBody @Validated ScheduleTaskFormDto form);

    /**
     * 修改任务定义；状态不变。
     *
     * @param id   任务主键
     * @param form 表单
     * @return 任务主键
     */
    @PostExchange("/{id}/update")
    @Operation(summary = "修改定时任务定义", description = "改定义不改状态；启用中则同步调度实例")
    Result<Long> update(@Parameter(description = "任务标识") @PathVariable Long id,
                        @RequestBody @Validated ScheduleTaskFormDto form);

    /**
     * 暂停任务。
     *
     * @param id 任务主键
     * @return 影响行数
     */
    @PostExchange("/{id}/pause")
    @Operation(summary = "暂停定时任务", description = "启用 → 暂停，并取消调度实例")
    Result<Integer> pause(@Parameter(description = "任务标识") @PathVariable Long id);

    /**
     * 恢复任务。
     *
     * @param id 任务主键
     * @return 影响行数
     */
    @PostExchange("/{id}/resume")
    @Operation(summary = "恢复定时任务", description = "暂停或结束 → 启用；仅一次且时间已过则拒绝")
    Result<Integer> resume(@Parameter(description = "任务标识") @PathVariable Long id);

    /**
     * 立即执行一次（异步受理）。
     *
     * @param id 任务主键
     * @return 受理成功返回 1
     */
    @PostExchange("/{id}/run_now")
    @Operation(summary = "立即执行定时任务", description = "异步执行，不影响周期；任何状态都可")
    Result<Integer> runNow(@Parameter(description = "任务标识") @PathVariable Long id);

    /**
     * 删除任务（逻辑删除并取消调度实例）。
     *
     * @param id 任务主键
     * @return 影响行数
     */
    @DeleteExchange("/{id}")
    @Operation(summary = "删除定时任务", description = "本人校验后逻辑删除并取消调度实例；执行记录保留到保留期")
    Result<Integer> delete(@Parameter(description = "任务标识") @PathVariable Long id);
}