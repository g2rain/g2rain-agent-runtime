package com.g2rain.agent.runtime.dao;

import com.g2rain.agent.runtime.dao.po.ChatMessagePo;
import com.g2rain.agent.runtime.dao.po.DialogueHit;
import com.g2rain.agent.runtime.dto.ChatMessageSelectDto;
import com.g2rain.data.isolation.annotations.DataIsolation;
import com.g2rain.data.isolation.annotations.IgnoreIsolation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * 聊天消息表数据访问接口
 * 表名: chat_message
 *
 * @author G2rain Generator
 */
@Mapper
@DataIsolation(organIdPropertyName = "organId", organIdColumnName = "organ_id")
public interface ChatMessageDao {

    /**
     * 插入单条记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int insert(ChatMessagePo entity);

    /**
     * 批量插入记录
     *
     * @param list 实体对象列表
     * @return 影响行数
     */
    int insertMultiple(List<ChatMessagePo> list);

    /**
     * 根据 ID 更新记录
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    int update(ChatMessagePo entity);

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
    int updateByVersion(ChatMessagePo entity);

    /**
     * 根据 ID 查询记录
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    ChatMessagePo selectById(Long id);

    /**
     * 根据查询入参 DTO 筛选列表
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    List<ChatMessagePo> selectList(ChatMessageSelectDto selectDto);

    /**
     * 会话消息游标分页：取 {@code (created_at_ms, id)} 严格小于游标的最近 {@code size} 条，按时间正序返回。
     *
     * @param organId        机构
     * @param conversationId 会话
     * @param beforeMs       游标时间；可空为最近一批
     * @param beforeId       游标行主键；可空
     * @param size           本批条数
     * @return 按时间正序的实体列表
     */
    List<ChatMessagePo> selectByCursor(@Param("organId") Long organId,
                                       @Param("conversationId") String conversationId,
                                       @Param("beforeMs") Long beforeMs,
                                       @Param("beforeId") Long beforeId,
                                       @Param("size") int size);

    /**
     * 插入单条记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int insertWithoutIsolation(ChatMessagePo entity);

    /**
     * 根据ID更新记录（忽略数据隔离）
     *
     * @param entity 实体对象
     * @return 影响行数
     */
    @IgnoreIsolation
    int updateWithoutIsolation(ChatMessagePo entity);

    /**
     * 根据ID查询记录（忽略数据隔离）
     *
     * @param id 主键 ID
     * @return 实体对象
     */
    @IgnoreIsolation
    ChatMessagePo selectByIdWithoutIsolation(Long id);

    /**
     * 根据查询入参DTO筛选列表（忽略数据隔离）
     *
     * @param selectDto 查询条件 DTO
     * @return 实体对象列表
     */
    @IgnoreIsolation
    List<ChatMessagePo> selectListWithoutIsolation(ChatMessageSelectDto selectDto);

    /**
     * 按关键词检索不带节点的历史消息。机构条件写在语句里，不走数据隔离拦截。
     *
     * @param organId        机构
     * @param conversationId 本会话；检索我的全部会话时为空
     * @param userId         当前用户；检索本会话时为空
     * @param query          BOOLEAN MODE 查询串
     * @param sinceMs        起始毫秒；可空
     * @param untilMs        结束毫秒；可空
     * @param offset         跳过的条数
     * @param limit          最多返回的条数
     * @return 按创建时间倒序的命中；最多 {@code limit} 条
     */
    @IgnoreIsolation
    List<DialogueHit> searchDialogue(@Param("organId") Long organId,
                                     @Param("conversationId") @Nullable String conversationId,
                                     @Param("userId") @Nullable Long userId,
                                     @Param("query") String query,
                                     @Param("sinceMs") @Nullable Long sinceMs,
                                     @Param("untilMs") @Nullable Long untilMs,
                                     @Param("offset") int offset,
                                     @Param("limit") int limit);
}
