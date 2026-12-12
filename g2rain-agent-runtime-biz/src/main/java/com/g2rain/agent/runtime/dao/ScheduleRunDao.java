package com.g2rain.agent.runtime.dao;

import com.g2rain.agent.runtime.dao.po.ScheduleRunPo;
import com.g2rain.agent.runtime.dto.ScheduleRunSelectDto;
import com.g2rain.data.isolation.annotations.DataIsolation;
import com.g2rain.data.isolation.annotations.IgnoreIsolation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 定时任务执行记录表数据访问接口
 * 表名: schedule_run
 *
 * @author G2rain Generator
 */
@Mapper
@DataIsolation(organIdPropertyName = "organId", organIdColumnName = "organ_id")
public interface ScheduleRunDao {

    /**
     * 插入单条记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int insert(ScheduleRunPo entity);

    /**
     * 批量插入记录
     *
     * @param list 实体对象列表
     * @return 影响行数
     */
    int insertMultiple(List<ScheduleRunPo> list);

    /**
     * 根据 ID 更新记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int update(ScheduleRunPo entity);

    /**
     * 根据 ID 删除记录
     *
     * @param id 主键 ID
     * @return 影响行数
     */
    int delete(Long id);

    /**
     * 根据ID和Version更新记录（乐观锁更新）
     *
     * @param entity 实体对象（必须包含version字段）
     * @return 影响行数
     */
    int updateByVersion(ScheduleRunPo entity);

    /**
     * 根据 ID 查询记录
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    ScheduleRunPo selectById(Long id);

    /**
     * 根据查询入参 DTO 筛选列表
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    List<ScheduleRunPo> selectList(ScheduleRunSelectDto selectDto);

    /**
     * 插入单条记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int insertWithoutIsolation(ScheduleRunPo entity);

    /**
     * 根据ID更新记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int updateWithoutIsolation(ScheduleRunPo entity);

    /**
     * 根据ID查询记录（忽略数据隔离）
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    @IgnoreIsolation
    ScheduleRunPo selectByIdWithoutIsolation(Long id);

    /**
     * 根据查询入参DTO筛选列表（忽略数据隔离）
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    @IgnoreIsolation
    List<ScheduleRunPo> selectListWithoutIsolation(ScheduleRunSelectDto selectDto);

    /**
     * 将仍为 RUNNING 的执行记录收口；条件 {@code status = 'RUNNING'}，返回影响行数。
     *
     * @param entity 含 id 与待写入的收口字段
     * @return 影响行数（0 表示已被其它线程收口）
     */
    @IgnoreIsolation
    int finishRunning(ScheduleRunPo entity);

    /**
     * 最近若干条已结算执行记录（非 SKIPPED、非 RUNNING），按 fire_at 倒序。
     *
     * @param taskId 任务 ID
     * @param limit  条数
     * @return 执行记录列表
     */
    @IgnoreIsolation
    List<ScheduleRunPo> selectLatestSettled(@Param("taskId") Long taskId, @Param("limit") int limit);

    /**
     * 超时仍 RUNNING 的执行记录。
     *
     * @param startedBefore 开始时间早于此刻
     * @return 挂死记录列表
     */
    @IgnoreIsolation
    List<ScheduleRunPo> selectStale(@Param("startedBefore") LocalDateTime startedBefore);

    /**
     * 物理删除创建时间早于截止日期的执行记录。
     *
     * @param time 保留起点
     * @return 删除行数
     */
    @IgnoreIsolation
    int deleteBefore(@Param("time") LocalDateTime time);

    /**
     * 某任务的执行记录，按 fire_at 倒序（走数据隔离，供分页）。
     *
     * @param taskId 任务 ID
     * @return 执行记录列表
     */
    List<ScheduleRunPo> selectByTask(@Param("taskId") Long taskId);

    /**
     * 未读执行记录（含 SKIPPED），按 fire_at 倒序，最多 {@code limit} 条。
     *
     * @param taskIds 当前用户的任务 ID 集合
     * @param limit   条数上限
     * @return 未读记录
     */
    List<ScheduleRunPo> selectUnread(@Param("taskIds") List<Long> taskIds, @Param("limit") int limit);
}
