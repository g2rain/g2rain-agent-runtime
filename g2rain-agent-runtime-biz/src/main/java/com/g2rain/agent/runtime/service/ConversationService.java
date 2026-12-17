package com.g2rain.agent.runtime.service;


import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.TurnResult;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.vo.ChatConversationVo;
import com.g2rain.agent.runtime.vo.ChatMessageVo;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * ConversationService（会话服务）：对外提供「发一轮用户输入」的业务入口。
 * <p>
 * Turn（本轮）= 一次用户请求从进入到产出结果的完整处理。
 * 调用方组装 {@link TurnRequest}，经 {@link #send} 跑完本轮后拿回 {@link TurnResult}。
 * 例：用户说「帮我订明早的会议室」→ 填好渠道与用户输入调用 send → 得到含会话 id、状态、回复的结果。
 *
 * @author alpha
 * @since 2026/8/21
 */
public interface ConversationService {

    /**
     * 发送一轮用户请求，驱动本轮流水线并返回结果。
     * <p>
     * 新建会话时可由实现侧补 conversationId；已有会话则在同一会话上串行续聊。
     *
     * @param request 本轮请求（渠道、会话 id、用户输入、可选续跑动作等）
     * @return 本轮执行结果（会话 id、状态、回复文案等）
     */
    TurnResult send(TurnRequest request);

    /**
     * 当前主体（员工或匿名访客）的会话列表，按最近消息时间倒序的游标分页。
     * <p>
     * 与通用 CRUD 区分：通用接口按机构隔离，供管理平台查看整个机构的会话；这里只返回当前主体自己的数据。
     * </p>
     *
     * @param beforeTime 游标时间（与 {@code lastMessageTime} 同格式）；与 beforeId 一起表示上一批最后一条；可空为第一页
     * @param beforeId   游标行主键；可空
     * @param size       本批条数；可空用配置缺省，超过上限按上限
     * @return 本批会话；条数小于 size 即没有更多
     */
    List<ChatConversationVo> listConversations(@Nullable String beforeTime, @Nullable Long beforeId, @Nullable Integer size);

    /**
     * 当前主体某个会话的消息游标分页；会话须属于当前主体。
     * <p>取严格早于游标的最近一批，按时间正序返回。</p>
     *
     * @param conversationId 会话标识
     * @param beforeMs       游标时间（createdAtMs）；可空为最近一批
     * @param beforeId       游标行主键；可空
     * @param size           本批条数；可空用配置缺省，超过上限按上限
     * @return 本批消息；条数小于 size 即没有更早
     */
    List<ChatMessageVo> listMessages(String conversationId, @Nullable Long beforeMs, @Nullable Long beforeId,
                                     @Nullable Integer size);

    /**
     * 某条消息的附件列表（生成状态与 fileId 按 {@code media_generation} 回填）；会话须属于当前主体。
     *
     * @param messageId 消息业务标识
     * @return 回填后的附件；无附件时为空列表
     */
    List<Attachment> listAttachments(String messageId);

    /**
     * 校验会话属于当前主体；不存在或不属于时抛无权。
     *
     * @param conversationId 会话标识
     */
    void ensureConversationOwned(String conversationId);

    /**
     * 删除当前主体的会话；会话须属于当前主体。
     *
     * @param conversationId 会话标识（客户端由 TITLE 事件即可得知，无需主键）
     * @return 影响行数
     */
    int deleteConversation(String conversationId);
}
