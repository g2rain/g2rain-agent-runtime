package com.g2rain.agent.runtime.controller;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.model.Result;
import com.g2rain.agent.runtime.api.ScheduleRunApi;
import com.g2rain.agent.runtime.dto.ScheduleRunAddDto;
import com.g2rain.agent.runtime.dto.ScheduleRunDto;
import com.g2rain.agent.runtime.dto.ScheduleRunEditDto;
import com.g2rain.agent.runtime.dto.ScheduleRunSelectDto;
import com.g2rain.agent.runtime.service.ScheduleRunService;
import com.g2rain.agent.runtime.vo.ScheduleRunVo;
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
 * 定时任务执行记录表控制器
 * 表名: schedule_run
 *
 * @author G2rain Generator
 */
@RestController
@RequestMapping("/schedule_run")
public class ScheduleRunController implements ScheduleRunApi {

    @Resource(name = "scheduleRunServiceImpl")
    private ScheduleRunService scheduleRunService;

    @Override
    public Result<List<ScheduleRunVo>> selectList(ScheduleRunSelectDto selectDto) {
        return Result.success(scheduleRunService.selectList(selectDto));
    }

    @Override
    public Result<PageData<ScheduleRunVo>> selectPage(PageSelectListDto<ScheduleRunSelectDto> selectDto) {
        return Result.successPage(scheduleRunService.selectPage(selectDto));
    }

    @PostMapping("/save")
    @Operation(summary = "新增或更新定时任务执行记录表信息", description = "新增或更新定时任务执行记录表基础信息")
    public Result<Long> save(@RequestBody ScheduleRunDto dto) {
        return Result.success(scheduleRunService.save(dto));
    }

    /**
     * 新增数据。
     *
     * @param dto 新增入参
     * @return 新增记录的主键
     */
    @PostMapping("/add")
    @Operation(summary = "新增定时任务执行记录表", description = "新增定时任务执行记录表，必填字段在请求参数中单独标记")
    public Result<Long> add(@RequestBody @Validated ScheduleRunAddDto dto) {
        return Result.success(scheduleRunService.add(dto));
    }

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param dto 修改入参
     * @return 修改记录的主键
     */
    @PostMapping("/edit")
    @Operation(summary = "修改定时任务执行记录表", description = "修改定时任务执行记录表：只传要修改的字段，未传的字段不修改")
    public Result<Long> edit(@RequestBody @Validated ScheduleRunEditDto dto) {
        return Result.success(scheduleRunService.edit(dto));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除定时任务执行记录表记录", description = "根据主键删除定时任务执行记录表记录")
    public Result<Integer> delete(@Parameter(description = "定时任务执行记录表标识") @PathVariable Long id) {
        return Result.success(scheduleRunService.delete(id));
    }

    @Override
    public Result<PageData<ScheduleRunVo>> mine(PageSelectListDto<ScheduleRunSelectDto> selectDto) {
        return Result.successPage(scheduleRunService.mine(selectDto));
    }

    @Override
    public Result<List<ScheduleRunVo>> unread() {
        return Result.success(scheduleRunService.unread());
    }

    @Override
    public Result<Integer> read(Long id) {
        return Result.success(scheduleRunService.read(id));
    }
}