package com.g2rain.agent.runtime.dao;

import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleTaskSelectDto;
import com.g2rain.data.isolation.annotations.DataIsolation;
import com.g2rain.data.isolation.annotations.IgnoreIsolation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.jspecify.annotations.Nullable;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 定时任务表数据访问接口
 * 表名: schedule_task
 *
 * @author G2rain Generator
 */
@Mapper
@DataIsolation(organIdPropertyName = "organId", organIdColumnName = "organ_id")
public interface ScheduleTaskDao {

    /**
     * 插入单条记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int insert(ScheduleTaskPo entity);

    /**
     * 批量插入记录
     *
     * @param list 实体对象列表
     * @return 影响行数
     */
    int insertMultiple(List<ScheduleTaskPo> list);

    /**
     * 根据 ID 更新记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int update(ScheduleTaskPo entity);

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
    int updateByVersion(ScheduleTaskPo entity);

    /**
     * 根据 ID 查询记录
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    ScheduleTaskPo selectById(Long id);

    /**
     * 根据查询入参 DTO 筛选列表
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    List<ScheduleTaskPo> selectList(ScheduleTaskSelectDto selectDto);

    /**
     * 插入单条记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int insertWithoutIsolation(ScheduleTaskPo entity);

    /**
     * 根据ID更新记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int updateWithoutIsolation(ScheduleTaskPo entity);

    /**
     * 根据ID查询记录（忽略数据隔离）
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    @IgnoreIsolation
    ScheduleTaskPo selectByIdWithoutIsolation(Long id);

    /**
     * 根据查询入参DTO筛选列表（忽略数据隔离）
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    @IgnoreIsolation
    List<ScheduleTaskPo> selectListWithoutIsolation(ScheduleTaskSelectDto selectDto);

    /**
     * 按 id 更新任务定义字段（含可空的 cron / run_at）；走数据隔离。
     *
     * @param entity 含 id 与定义字段
     * @return 影响行数
     */
    int updateDefinition(ScheduleTaskPo entity);

    /**
     * 更新任务状态与暂停原因（忽略数据隔离）；{@code pauseReason} 可为空。
     *
     * @param id          任务 ID
     * @param status      新状态
     * @param pauseReason 暂停原因错误码；可空
     * @return 影响行数
     */
    @IgnoreIsolation
    int updateStatus(@Param("id") Long id, @Param("status") String status,
                     @Param("pauseReason") @Nullable String pauseReason);

    /**
     * 更新下次执行时间（忽略数据隔离）；{@code nextFireAt} 可为空。
     *
     * @param id         任务 ID
     * @param nextFireAt 下次执行时间；可空表示清空
     * @return 影响行数
     */
    @IgnoreIsolation
    int updateNextFire(@Param("id") Long id, @Param("nextFireAt") @Nullable LocalDateTime nextFireAt);

    /**
     * 记录一次触发：写入最近执行时间并累加执行次数（忽略数据隔离）。
     *
     * @param id     任务 ID
     * @param fireAt 本次触发时间
     * @return 影响行数
     */
    @IgnoreIsolation
    int markFired(@Param("id") Long id, @Param("fireAt") LocalDateTime fireAt);
}
