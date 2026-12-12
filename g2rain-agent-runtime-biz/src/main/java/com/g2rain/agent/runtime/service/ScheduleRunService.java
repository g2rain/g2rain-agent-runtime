package com.g2rain.agent.runtime.service;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.agent.runtime.dto.ScheduleRunAddDto;
import com.g2rain.agent.runtime.dto.ScheduleRunDto;
import com.g2rain.agent.runtime.dto.ScheduleRunEditDto;
import com.g2rain.agent.runtime.dto.ScheduleRunSelectDto;
import com.g2rain.agent.runtime.vo.ScheduleRunVo;

import java.util.List;

/**
 * 定时任务执行记录表服务接口
 * 表名: schedule_run
 *
 * @author G2rain Generator
 */
public interface ScheduleRunService {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return VO 对象列表
     */
    List<ScheduleRunVo> selectList(ScheduleRunSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页 VO 数据
     */
    PageData<ScheduleRunVo> selectPage(PageSelectListDto<ScheduleRunSelectDto> selectDto);

    /**
     * 新增或更新数据
     *
     * @param dto 数据传输对象
     * @return 操作结果（影响行数）
     */
    Long save(ScheduleRunDto dto);

    /**
     * 新增数据。
     *
     * @param addDto 新增入参
     * @return 新增记录的主键
     */
    Long add(ScheduleRunAddDto addDto);

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param editDto 修改入参
     * @return 修改记录的主键
     */
    Long edit(ScheduleRunEditDto editDto);

    /**
     * 根据 ID 删除数据
     *
     * @param id 主键 ID
     * @return 操作结果（影响行数）
     */
    int delete(Long id);

    /**
     * 某任务的执行记录分页；任务须属于当前用户。
     *
     * @param selectDto 分页入参，query.taskId 必填
     * @return 分页 VO
     */
    PageData<ScheduleRunVo> mine(PageSelectListDto<ScheduleRunSelectDto> selectDto);

    /**
     * 当前用户全部任务的未读执行记录。
     *
     * @return 未读 VO 列表
     */
    List<ScheduleRunVo> unread();

    /**
     * 标记执行记录已读。
     *
     * @param id 执行记录主键
     * @return 影响行数
     */
    int read(Long id);
}