package com.g2rain.agent.runtime.dao;

import com.g2rain.agent.runtime.dao.po.ChatConversationPo;
import com.g2rain.agent.runtime.dto.ChatConversationSelectDto;
import com.g2rain.data.isolation.annotations.DataIsolation;
import com.g2rain.data.isolation.annotations.IgnoreIsolation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 聊天会话表数据访问接口
 * 表名: chat_conversation
 *
 * @author G2rain Generator
 */
@Mapper
@DataIsolation(organIdPropertyName = "organId", organIdColumnName = "organ_id")
public interface ChatConversationDao {

    /**
     * 插入单条记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int insert(ChatConversationPo entity);

    /**
     * 批量插入记录
     *
     * @param list 实体对象列表
     * @return 影响行数
     */
    int insertMultiple(List<ChatConversationPo> list);

    /**
     * 根据 ID 更新记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int update(ChatConversationPo entity);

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
    int updateByVersion(ChatConversationPo entity);

    /**
     * 轮末 CAS：仅当 {@code state_version &lt; entity.stateVersion} 时推进，并写 session_shared / active_task_id。
     *
     * @param entity 须带 conversationId、stateVersion；sessionShared / activeTaskId 按本轮值（可空）
     * @return 影响行数；0 表示栅栏冲突或行不存在
     */
    int advanceStateVersion(ChatConversationPo entity);

    /**
     * 只刷新 {@code last_message_time}，不改 {@code version}。
     *
     * @param conversationId 会话 id
     * @param time           最后消息时间
     * @return 影响行数
     */
    int touchLastMessage(@Param("conversationId") String conversationId, @Param("time") LocalDateTime time);

    /**
     * 只写 {@code active_task_id}（与当前不同时），不改 {@code state_version} / {@code version}。
     *
     * @param conversationId 会话 id
     * @param taskId         活动任务 id
     * @return 影响行数
     */
    int bindActiveTask(@Param("conversationId") String conversationId, @Param("taskId") String taskId);

    /**
     * 按会话读取摘要与乐观锁版本。
     *
     * @param conversationId 会话 id
     * @return 会话行；不存在时为空
     */
    ChatConversationPo selectForSummary(@Param("conversationId") String conversationId);

    /**
     * 一次写入摘要三列。{@code version} 不匹配时影响行数为 0。
     *
     * @param entity 含 conversationId、version、summary、summaryUntilMs、summaryUntilMessageId
     * @return 影响行数
     */
    int updateSummary(ChatConversationPo entity);

    /**
     * 根据 ID 查询记录
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    ChatConversationPo selectById(Long id);

    /**
     * 根据查询入参 DTO 筛选列表
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    List<ChatConversationPo> selectList(ChatConversationSelectDto selectDto);

    /**
     * 摘要列表（不含 session_shared）
     *
     * @param selectDto 查询条件
     * @return 实体列表
     */
    List<ChatConversationPo> selectSummaryList(ChatConversationSelectDto selectDto);

    /**
     * 对话客户端会话游标分页：按 {@code last_message_time desc, id desc} 取严格小于游标的前 {@code size} 条；
     * {@code last_message_time} 为空的不返回。
     *
     * @param organId    机构
     * @param userIds    属主用户 id 集合
     * @param beforeTime 游标时间；可空为第一页
     * @param beforeId   游标行主键；可空
     * @param size       本批条数
     * @return 实体列表
     */
    List<ChatConversationPo> selectSummaryByCursor(@Param("organId") Long organId,
                                                   @Param("userIds") List<Long> userIds,
                                                   @Param("beforeTime") LocalDateTime beforeTime,
                                                   @Param("beforeId") Long beforeId,
                                                   @Param("size") int size);

    /**
     * 插入单条记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int insertWithoutIsolation(ChatConversationPo entity);

    /**
     * 根据ID更新记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int updateWithoutIsolation(ChatConversationPo entity);

    /**
     * 根据ID查询记录（忽略数据隔离）
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    @IgnoreIsolation
    ChatConversationPo selectByIdWithoutIsolation(Long id);

    /**
     * 根据查询入参DTO筛选列表（忽略数据隔离）
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    @IgnoreIsolation
    List<ChatConversationPo> selectListWithoutIsolation(ChatConversationSelectDto selectDto);
}
