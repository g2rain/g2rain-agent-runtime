package com.g2rain.agent.runtime.service;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.agent.runtime.dao.po.ChatConversationPo;
import com.g2rain.agent.runtime.dto.ChatConversationDto;
import com.g2rain.agent.runtime.dto.ChatConversationSelectDto;
import com.g2rain.agent.runtime.vo.ChatConversationVo;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 聊天会话表服务接口
 * 表名: chat_conversation
 *
 * @author G2rain Generator
 */
public interface ChatConversationService {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return VO 对象列表
     */
    List<ChatConversationVo> selectList(ChatConversationSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页 VO 数据
     */
    PageData<ChatConversationVo> selectPage(PageSelectListDto<ChatConversationSelectDto> selectDto);

    /**
     * 控制台/侧栏摘要列表（不含 session_shared）
     *
     * @param selectDto 查询条件
     * @return VO 列表
     */
    List<ChatConversationVo> selectSummaryList(ChatConversationSelectDto selectDto);

    /**
     * 对话客户端会话游标分页（不含 session_shared）。
     *
     * @param organId    机构
     * @param userIds    属主用户 id 集合
     * @param beforeTime 游标时间；可空为第一页
     * @param beforeId   游标行主键；可空
     * @param size       本批条数
     * @return VO 列表
     */
    List<ChatConversationVo> selectSummaryByCursor(Long organId, List<Long> userIds, LocalDateTime beforeTime,
                                                   Long beforeId, int size);

    /**
     * 摘要分页
     *
     * @param selectDto 分页查询
     * @return 分页 VO
     */
    PageData<ChatConversationVo> selectSummaryPage(PageSelectListDto<ChatConversationSelectDto> selectDto);

    /**
     * 新增或更新数据
     *
     * @param dto 数据传输对象
     * @return 操作结果（影响行数）
     */
    Long save(ChatConversationDto dto);

    /**
     * 轮末 CAS：推进 state_version，并写 session_shared / active_task_id。
     *
     * @param conversationId 会话 id
     * @param stateVersion   本轮栅栏版本
     * @param sessionShared  会话共享 JSON；可空
     * @param activeTaskId   活跃任务；终态可空
     * @return 影响行数；0 表示冲突或行不存在
     */
    int advanceStateVersion(String conversationId, long stateVersion, String sessionShared, String activeTaskId);

    /**
     * 只刷新 {@code last_message_time}。
     *
     * @param conversationId 会话 id
     * @param time           最后消息时间
     * @return 影响行数
     */
    int touchLastMessage(String conversationId, LocalDateTime time);

    /**
     * 只写 {@code active_task_id}（与当前不同时），不改 {@code state_version}。
     *
     * @param conversationId 会话 id
     * @param taskId         活动任务 id
     * @return 影响行数
     */
    int bindActiveTask(String conversationId, String taskId);

    /**
     * 按会话读取摘要与乐观锁版本。
     *
     * @param conversationId 会话 id
     * @return 会话行；不存在时为空
     */
    ChatConversationPo selectForSummary(String conversationId);

    /**
     * 一次写入摘要三列。版本不匹配时返回 0。
     *
     * @param conversationId       会话 id
     * @param version              读到的版本
     * @param summary              摘要正文
     * @param summaryUntilMs       摘要边界时间
     * @param summaryUntilMessageId 摘要边界消息
     * @return 影响行数
     */
    int updateSummary(String conversationId, int version, String summary, long summaryUntilMs, String summaryUntilMessageId);

    /**
     * 根据 ID 删除数据
     *
     * @param id 主键 ID
     * @return 操作结果（影响行数）
     */
    int delete(Long id);
}