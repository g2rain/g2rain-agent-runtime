package com.g2rain.agent.runtime.service;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskAddDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskEditDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskFormDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskSelectDto;
import com.g2rain.agent.runtime.vo.ScheduleTaskVo;

import java.util.List;

/**
 * 定时任务表服务接口
 * 表名: schedule_task
 *
 * @author G2rain Generator
 */
public interface ScheduleTaskService {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return VO 对象列表
     */
    List<ScheduleTaskVo> selectList(ScheduleTaskSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页 VO 数据
     */
    PageData<ScheduleTaskVo> selectPage(PageSelectListDto<ScheduleTaskSelectDto> selectDto);

    /**
     * 新增或更新数据
     *
     * @param dto 数据传输对象
     * @return 操作结果（影响行数）
     */
    Long save(ScheduleTaskDto dto);

    /**
     * 新增数据。
     *
     * @param addDto 新增入参
     * @return 新增记录的主键
     */
    Long add(ScheduleTaskAddDto addDto);

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param editDto 修改入参
     * @return 修改记录的主键
     */
    Long edit(ScheduleTaskEditDto editDto);

    /**
     * 根据 ID 删除数据
     *
     * @param id 主键 ID
     * @return 操作结果（影响行数）
     */
    int delete(Long id);

    /**
     * 当前用户的任务，按创建时间倒序。
     *
     * @return 任务 VO 列表
     */
    List<ScheduleTaskVo> mine();

    /**
     * 创建定时任务并同步调度实例。
     *
     * @param form 表单
     * @return 新任务主键
     */
    Long create(ScheduleTaskFormDto form);

    /**
     * 修改任务定义；启用中则同步调度实例。
     *
     * @param id   任务主键
     * @param form 表单
     * @return 任务主键
     */
    Long update(Long id, ScheduleTaskFormDto form);

    /**
     * 暂停任务并取消调度实例。
     *
     * @param id 任务主键
     * @return 影响行数
     */
    int pause(Long id);

    /**
     * 恢复任务并同步调度实例。
     *
     * @param id 任务主键
     * @return 影响行数
     */
    int resume(Long id);

    /**
     * 立即执行（异步受理）。
     *
     * @param id 任务主键
     * @return 受理成功返回 1
     */
    int runNow(Long id);
}