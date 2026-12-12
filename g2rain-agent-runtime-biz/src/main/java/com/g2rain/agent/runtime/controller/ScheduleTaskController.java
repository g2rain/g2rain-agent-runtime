package com.g2rain.agent.runtime.controller;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.model.Result;
import com.g2rain.agent.runtime.api.ScheduleTaskApi;
import com.g2rain.agent.runtime.dto.ScheduleTaskAddDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskEditDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskSelectDto;
import com.g2rain.agent.runtime.service.ScheduleTaskService;
import com.g2rain.agent.runtime.vo.ScheduleTaskVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.annotation.Resource;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 定时任务表控制器
 * 表名: schedule_task
 *
 * @author G2rain Generator
 */
@RestController
@RequestMapping("/schedule_task")
public class ScheduleTaskController implements ScheduleTaskApi {

    @Resource(name = "scheduleTaskServiceImpl")
    private ScheduleTaskService scheduleTaskService;

    @Override
    public Result<List<ScheduleTaskVo>> selectList(ScheduleTaskSelectDto selectDto) {
        return Result.success(scheduleTaskService.selectList(selectDto));
    }

    @Override
    public Result<PageData<ScheduleTaskVo>> selectPage(PageSelectListDto<ScheduleTaskSelectDto> selectDto) {
        return Result.successPage(scheduleTaskService.selectPage(selectDto));
    }

    @PostMapping("/save")
    @Operation(summary = "新增或更新定时任务表信息", description = "新增或更新定时任务表基础信息")
    public Result<Long> save(@RequestBody ScheduleTaskDto dto) {
        return Result.success(scheduleTaskService.save(dto));
    }

    /**
     * 新增数据。
     *
     * @param dto 新增入参
     * @return 新增记录的主键
     */
    @PostMapping("/add")
    @Operation(summary = "新增定时任务表", description = "新增定时任务表，必填字段在请求参数中单独标记")
    public Result<Long> add(@RequestBody @Validated ScheduleTaskAddDto dto) {
        return Result.success(scheduleTaskService.add(dto));
    }

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param dto 修改入参
     * @return 修改记录的主键
     */
    @PostMapping("/edit")
    @Operation(summary = "修改定时任务表", description = "修改定时任务表：只传要修改的字段，未传的字段不修改")
    public Result<Long> edit(@RequestBody @Validated ScheduleTaskEditDto dto) {
        return Result.success(scheduleTaskService.edit(dto));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除定时任务表记录", description = "根据主键删除定时任务表记录")
    public Result<Integer> delete(@Parameter(description = "定时任务表标识") @PathVariable Long id) {
        return Result.success(scheduleTaskService.delete(id));
    }
}