package com.g2rain.agent.runtime.engine.state.repo;

import com.g2rain.agent.runtime.dao.po.ChatConversationPo;
import com.g2rain.agent.runtime.converter.ChatMessageConverter;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.MessageType;
import com.g2rain.agent.runtime.dto.ChatConversationDto;
import com.g2rain.agent.runtime.dto.ChatConversationSelectDto;
import com.g2rain.agent.runtime.dto.ChatMessageDto;
import com.g2rain.agent.runtime.dto.ChatMessageSelectDto;
import com.g2rain.agent.runtime.engine.state.StateCodec;
import com.g2rain.agent.runtime.service.ChatConversationService;
import com.g2rain.agent.runtime.service.ChatMessageService;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.vo.ChatConversationVo;
import com.g2rain.agent.runtime.vo.ChatMessageVo;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.utils.Strings;
import com.g2rain.common.web.PrincipalContextHolder;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 会话仓储：{@code chat_conversation}、{@code chat_message} 的读写。
 *
 * @author alpha
 * @since 2026/10/12
 */
@Component
@RequiredArgsConstructor
public class ConversationRepository {

    /**
     * 会话标题字符上限：取首条用户消息的前 64 个字符，会话列表与观测页展示用；列宽另留余量。
     */
    private static final int CONV_TITLE_MAX = 64;

    /**
     * {@code chat_message.channel} 上限。
     */
    private static final int MSG_CHANNEL_MAX = 32;

    /**
     * {@code chat_message.model} 上限。
     */
    private static final int MSG_MODEL_MAX = 128;

    /**
     * 会话主表服务。
     */
    private final ChatConversationService chatConversationService;

    /**
     * 交互消息表服务。
     */
    private final ChatMessageService chatMessageService;

    /**
     * 按会话 id 读主表行。
     *
     * @param conversationId 会话 id
     * @return 行；没有为 {@code null}
     */
    public @Nullable ChatConversationVo find(String conversationId) {
        ChatConversationSelectDto query = new ChatConversationSelectDto();
        query.setConversationId(conversationId);
        List<ChatConversationVo> list = chatConversationService.selectList(query);
        return list.isEmpty() ? null : list.getFirst();
    }

    /**
     * 新建会话行；已存在则跳过。失败向上抛。
     *
     * @param conversationId 会话 id
     * @param userId         所属用户
     * @param titleHint      可选标题
     * @return 新建时写入的标题；已存在或无标题时为空
     */
    public @Nullable String create(String conversationId, Long userId, @Nullable String titleHint) {
        // 调用方已用 find 确认不存在，不再重复查询
        String title = Strings.isNotBlank(titleHint) ? RuntimeUtils.clip(titleHint.trim(), CONV_TITLE_MAX) : null;
        ChatConversationDto dto = new ChatConversationDto();
        dto.setConversationId(conversationId);
        dto.setOrganId(PrincipalContextHolder.getOrganId());
        dto.setUserId(userId);
        dto.setStateVersion(0L);
        dto.setTitle(title);
        chatConversationService.save(dto);
        return title;
    }

    /**
     * 从已查到的会话行回灌会话共享值。
     *
     * @param row 会话行；可空
     * @return 会话记忆（已确认、可跨任务继承的字段）；没有为不可变空 Map
     */
    public Map<String, Sourced<?>> loadSessionShared(@Nullable ChatConversationVo row) {
        JsonNode blob = sessionBlob(row);
        if (Objects.isNull(blob)) {
            return Map.of();
        }
        var shared = RepoSupport.JSON.convert(blob.get(StateCodec.SESSION_BLOB_SHARED), RepoSupport.SHARED_MAP);
        return Objects.isNull(shared) ? Map.of() : shared;
    }

    /**
     * 从已查到的会话行回灌模型容量。
     *
     * @param row 会话行；可空
     * @return 模型名 → 容量；没有为不可变空 Map
     */
    public Map<String, ModelCapacity> loadModelCapacities(@Nullable ChatConversationVo row) {
        JsonNode blob = sessionBlob(row);
        if (Objects.isNull(blob)) {
            return Map.of();
        }
        var capacities = RepoSupport.JSON.convert(blob.get(StateCodec.SESSION_BLOB_CAPACITIES),
            RepoSupport.MODEL_CAPACITY_MAP);
        return Objects.isNull(capacities) ? Map.of() : capacities;
    }

    /**
     * 从已查到的会话行回灌缺省选中模型名。
     *
     * @param row 会话行；可空
     * @return 缺省选中模型名；没有为 {@code null}
     */
    public @Nullable String loadDefaultSelectedModel(@Nullable ChatConversationVo row) {
        JsonNode blob = sessionBlob(row);
        if (Objects.isNull(blob)) {
            return null;
        }
        return Strings.blankToNull(RepoSupport.JSON.asString(blob.get(StateCodec.SESSION_BLOB_DEFAULT_MODEL)));
    }

    /**
     * 解析会话冷态 JSON 信封。
     */
    private static @Nullable JsonNode sessionBlob(@Nullable ChatConversationVo row) {
        if (Objects.isNull(row) || Strings.isBlank(row.getSessionShared())) {
            return null;
        }
        return RepoSupport.JSON.str2node(row.getSessionShared());
    }

    /**
     * 从 {@code chat_message} 回灌会话最近的对话，按时间正序返回。
     *
     * @param conversationId 会话 id
     * @param limit          最多条数
     * @return 消息
     */
    public List<DialogueMessage> loadDialogue(String conversationId, int limit) {
        List<ChatMessageVo> rows = new ArrayList<>(chatMessageService.selectLatest(conversationId, limit).reversed());
        List<DialogueMessage> messages = new ArrayList<>(rows.size());
        for (ChatMessageVo row : rows) {
            messages.add(toDialogue(row));
        }
        return List.copyOf(messages);
    }

    /**
     * 写入一条对话；入口登记和轮末增量落库都会调用此方法，失败直接向上抛出。
     *
     * @param conversationId 会话 id
     * @param taskId         任务 id；可空
     * @param message        消息
     * @param channel        渠道
     */
    public void insertMessage(String conversationId, @Nullable String taskId, DialogueMessage message, @Nullable String channel) {
        String messageId = Strings.isNotBlank(message.getMessageId()) ? message.getMessageId() : RuntimeUtils.uuid();
        ChatMessageDto dto = new ChatMessageDto();
        dto.setOrganId(PrincipalContextHolder.getOrganId());
        dto.setConversationId(conversationId);
        dto.setTaskId(taskId);
        dto.setNodeId(message.getNodeId());
        dto.setRound(message.getRound());
        dto.setMessageId(messageId);
        dto.setRole(Objects.requireNonNull(message.getRole()).name());
        dto.setMessageType(Objects.requireNonNull(message.getType()).name());
        dto.setContent(message.getText());
        dto.setAttachments(StateCodec.attachmentsJson(message.getAttachments()));
        dto.setCreatedAtMs(message.getCreatedAt());
        dto.setElapsedMs(message.getElapsedMs());
        if (Strings.isNotBlank(channel)) {
            dto.setChannel(RuntimeUtils.clip(channel.trim(), MSG_CHANNEL_MAX));
        }
        if (Strings.isNotBlank(message.getTraceId())) {
            dto.setTraceId(RuntimeUtils.clip(message.getTraceId(), RepoSupport.TRACE_MAX));
        }
        dto.setModel(RuntimeUtils.clip(message.getModel(), MSG_MODEL_MAX));
        chatMessageService.save(dto);
        touch(conversationId);
    }

    /**
     * 推进会话栅栏版本并写会话共享值与活动任务（CAS）。
     *
     * @param conversationId 会话 id
     * @param version        本轮栅栏版本
     * @param sessionShared  会话共享值 JSON；可空
     * @param activeTaskId   活动任务 id；可空
     * @return 影响行数；0 表示被栅栏挡下或会话不存在
     */
    public int advanceVersion(String conversationId, long version, @Nullable String sessionShared,
                              @Nullable String activeTaskId) {
        return chatConversationService.advanceStateVersion(conversationId, version, sessionShared, activeTaskId);
    }

    /**
     * 回填触发开启任务的用户消息的 task_id：该消息入库时任务尚未创建。
     *
     * @param messageId 触发消息 id；可空
     * @param taskId    任务 id
     */
    public void bindTask(@Nullable String messageId, String taskId) {
        if (Strings.isBlank(messageId)) {
            return;
        }

        ChatMessageSelectDto query = new ChatMessageSelectDto();
        query.setMessageId(messageId);
        chatMessageService.selectList(query).stream()
            .filter(vo -> Strings.isBlank(vo.getTaskId()))
            .forEach(vo -> {
                ChatMessageDto dto = ChatMessageConverter.INSTANCE.vo2dto(vo);
                dto.setTaskId(taskId);
                chatMessageService.save(dto);
            });
    }

    /**
     * 会话的活动任务不是 taskId 时改为 taskId；不动 state_version。
     *
     * @param conversationId 会话 id
     * @param taskId         活动任务 id
     */
    public void bindActiveTask(String conversationId, String taskId) {
        chatConversationService.bindActiveTask(conversationId, taskId);
    }

    /**
     * 读取摘要与乐观锁版本。
     *
     * @param conversationId 会话 id
     * @return 会话行；不存在时为 {@code null}
     */
    public @Nullable ChatConversationPo selectForSummary(String conversationId) {
        return chatConversationService.selectForSummary(conversationId);
    }

    /**
     * 一次写入摘要三列。版本不匹配时返回 0。
     *
     * @param conversationId        会话 id
     * @param version               读到的版本
     * @param summary               摘要正文
     * @param summaryUntilMs        摘要边界时间
     * @param summaryUntilMessageId 摘要边界消息
     * @return 影响行数
     */
    public int updateSummary(String conversationId, int version, String summary, long summaryUntilMs,
                             String summaryUntilMessageId) {
        return chatConversationService.updateSummary(conversationId, version, summary, summaryUntilMs,
            summaryUntilMessageId);
    }

    /**
     * 刷新会话最后消息时间。
     *
     * @param conversationId 会话 id
     */
    private void touch(String conversationId) {
        chatConversationService.touchLastMessage(conversationId, Moments.now());
    }

    /**
     * {@code chat_message} 行转对话消息。
     *
     * @param vo 表行
     * @return 对话消息
     */
    private DialogueMessage toDialogue(ChatMessageVo vo) {
        DialogueMessage message = new DialogueMessage();
        if (Strings.isNotBlank(vo.getRole())) {
            message.setRole(DialogueRole.valueOf(vo.getRole()));
        }
        message.setText(vo.getContent());
        message.setMessageId(vo.getMessageId());
        message.setTraceId(vo.getTraceId());
        if (Strings.isNotBlank(vo.getMessageType())) {
            message.setType(MessageType.valueOf(vo.getMessageType()));
        }
        message.setTaskId(vo.getTaskId());
        message.setNodeId(vo.getNodeId());
        message.setRound(vo.getRound());
        message.setModel(vo.getModel());
        message.setCreatedAt(Objects.requireNonNullElse(vo.getCreatedAtMs(), 0L));
        message.setElapsedMs(vo.getElapsedMs());
        message.setAttachments(vo.getAttachments());
        return message;
    }
}
