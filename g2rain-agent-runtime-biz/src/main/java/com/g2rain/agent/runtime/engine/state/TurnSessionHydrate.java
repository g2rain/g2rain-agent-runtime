package com.g2rain.agent.runtime.engine.state;



import lombok.extern.slf4j.Slf4j;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.NodeSpace;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.state.repo.CallRepository;
import com.g2rain.agent.runtime.engine.state.repo.ConversationRepository;
import com.g2rain.agent.runtime.engine.state.repo.GraphRepository;
import com.g2rain.agent.runtime.engine.state.repo.TaskRepository;
import com.g2rain.agent.runtime.engine.store.KeyTtl;
import com.g2rain.agent.runtime.engine.store.RenewResult;
import com.g2rain.agent.runtime.engine.store.StateStore;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.ConversationOwner;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.vo.ChatConversationVo;
import com.g2rain.agent.runtime.vo.TaskInstanceVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 从热态和冷存储重建一次请求的会话视图。
 *
 * <p>有活动任务时一次读入任务 Hash：{@code metadata} 与 {@code graph} 都在则只读 Redis；
 * 否则整份以 MySQL 为准。会话级 key 仍按缺失回落。
 * 旧 {@code lastTraceId} 非空或本轮从 MySQL 恢复任务时做中断规整。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
@Slf4j
@Component
public class TurnSessionHydrate {

    /**
     * Redis 热状态访问组件。
     */
    private final StateStore store;

    /**
     * 会话冷数据回源。
     */
    private final ConversationRepository conversations;

    /**
     * 任务冷数据回源。
     */
    private final TaskRepository tasks;

    /**
     * 图与节点空间冷数据回源。
     */
    private final GraphRepository graphs;

    /**
     * 证据头冷数据回源。
     */
    private final CallRepository calls;

    /**
     * 状态窗口与 TTL 配置。
     */
    private final RuntimeProperties properties;

    /**
     * 媒体支持：每轮开始按 generationId 回填本轮对话附件的状态与文件 ID。
     */
    private final TurnMediaSupport mediaSupport;

    /**
     * @param store         热态 Redis
     * @param conversations 会话仓储
     * @param tasks         任务仓储
     * @param graphs        图仓储
     * @param calls         工具调用仓储
     * @param properties    TTL 与窗口配置
     * @param mediaSupport  媒体支持
     */
    public TurnSessionHydrate(StateStore store, ConversationRepository conversations, TaskRepository tasks,
                              GraphRepository graphs, CallRepository calls, RuntimeProperties properties,
                              TurnMediaSupport mediaSupport) {
        this.store = store;
        this.conversations = conversations;
        this.tasks = tasks;
        this.graphs = graphs;
        this.calls = calls;
        this.properties = properties;
        this.mediaSupport = mediaSupport;
    }

    /**
     * 回灌会话热态并更新本轮租约，返回尚未登记当前用户消息的本轮视图。
     *
     * @param request 本轮请求
     * @return 本轮视图
     */
    public DefaultTurnScope load(TurnRequest request) {
        ConversationOwner owner = ConversationOwner.current();
        Long organ = owner.organId();
        Long ownerId = owner.ownerId();
        if (Objects.isNull(organ) || Objects.isNull(ownerId)) {
            throw new BusinessException(RuntimeErrorCode.STATE_UNAVAILABLE);
        }

        String organId = Long.toString(organ);
        String ownerIdText = Long.toString(ownerId);
        String traceId = RuntimeUtils.requireTraceId();
        String conversationId = request.getConversationId();
        SessionKeys keys = new SessionKeys(organId, conversationId);
        FenceLoad fenceLoad = loadFence(keys, conversationId, ownerIdText, owner);
        String titleHint = Strings.isNotBlank(request.getTitle()) ? request.getTitle() : request.getUserInput();
        String createdTitle = Objects.isNull(fenceLoad.row())
            ? conversations.create(conversationId, ownerId, titleHint)
            : null;
        DialogueLoad dialogueLoad = loadDialogue(keys, conversationId, fenceLoad.row());
        // 热态 / 冷态都只在本轮开始回填一次，后续意图、规划、ReAct、目标证据与看图提问共用
        mediaSupport.hydrateGenerationFields(dialogueLoad.dialogue(), DialogueMessage::getAttachments,
            DialogueMessage::setAttachments);
        TaskGroupLoad groupLoad = loadTaskGroup(keys, fenceLoad.fence(), conversationId);
        ConversationFence fence = groupLoad.fence();
        DefaultTurnScope turn = new DefaultTurnScope(organ, ownerId, traceId, fence, dialogueLoad.dialogue(),
            dialogueLoad.records(), dialogueLoad.entities(), groupLoad.task(), groupLoad.graph(),
            groupLoad.checkpoint(), groupLoad.shared(), groupLoad.prior(), dialogueLoad.sessionShared(),
            properties.getState().getDialogueMax(), properties.getAttachment().getMaxPerTurn(),
            properties.getAttachment().getMaxChars());
        turn.restoreModelCapacities(dialogueLoad.modelCapacities(), dialogueLoad.defaultSelectedModel());
        turn.rememberSummary(summaryOf(fenceLoad.hash(), fenceLoad.row()));
        turn.markCreated(createdTitle);
        if (dialogueLoad.dialogueFromMysql()) {
            turn.markDialogueRewritten();
        }
        if (dialogueLoad.recordsFromMysql()) {
            turn.markRecordsRewritten();
        }
        attachTaskGroup(turn, groupLoad);
        return renewTurn(turn, keys, fence, groupLoad.cold());
    }

    /**
     * 读会话栅栏：Redis state + 会话行回灌 userId / version / activeTaskId。
     *
     * @param keys           会话 Redis key
     * @param conversationId 会话 id
     * @param ownerIdText    当前主属主 id 文本
     * @param owner          会话归属
     * @return 栅栏装载结果
     */
    private FenceLoad loadFence(SessionKeys keys, String conversationId, String ownerIdText, ConversationOwner owner) {
        Map<String, String> hash;
        try {
            hash = store.hGetAll(keys.state());
        } catch (RuntimeException e) {
            log.error("failed to load", e);
            throw new BusinessException(RuntimeErrorCode.STATE_UNAVAILABLE);
        }
        ChatConversationVo row = conversations.find(conversationId);
        ConversationFence fence = StateCodec.fence(conversationId, hash);
        // Redis state 未命中：从 chat_conversation 回灌 version / activeTaskId / userId
        if (Collections.isEmpty(hash) && Objects.nonNull(row)) {
            Long rowUserId = row.getUserId();
            String rowUser = Objects.nonNull(rowUserId) ? Long.toString(rowUserId) : null;
            long version = Objects.requireNonNullElse(row.getStateVersion(), 0L);
            fence = new ConversationFence(conversationId, rowUser, row.getActiveTaskId(), version, null,
                System.currentTimeMillis());
        } else if (Strings.isBlank(fence.userId()) && Objects.nonNull(row)) {
            Long rowUserId = row.getUserId();
            if (Objects.nonNull(rowUserId)) {
                fence = fence.withUser(Long.toString(rowUserId));
            }
        }
        if (Strings.isBlank(fence.userId())) {
            fence = fence.withUser(ownerIdText);
        }
        if (!owner.owns(fence.userId())) {
            throw new BusinessException(RuntimeErrorCode.CONVERSATION_FORBIDDEN);
        }
        return new FenceLoad(hash, row, fence);
    }

    /**
     * 读交互历史、任务记录、实体与会话共享。
     *
     * @param keys           会话 Redis key
     * @param conversationId 会话 id
     * @param row            已查到的会话行；可空
     * @return 对话装载结果
     */
    private DialogueLoad loadDialogue(SessionKeys keys, String conversationId, @Nullable ChatConversationVo row) {
        int dialogueMax = properties.getState().getDialogueMax();
        List<DialogueMessage> dialogue = StateCodec.dialogue(
            store.lRange(keys.dialogue(), 0, dialogueMax - 1L));
        boolean dialogueFromMysql = false;
        if (Collections.isEmpty(dialogue)) {
            dialogue = conversations.loadDialogue(conversationId, dialogueMax);
            dialogueFromMysql = Collections.isNotEmpty(dialogue);
        }
        List<TaskRecord> records = StateCodec.records(
            store.lRange(keys.records(), 0, properties.getState().getRecordsMax() - 1L));
        boolean recordsFromMysql = false;
        if (Collections.isEmpty(records)) {
            records = tasks.loadRecords(conversationId, properties.getState().getRecordsMax());
            recordsFromMysql = Collections.isNotEmpty(records);
        }
        Map<String, String> entitiesHash = store.hGetAll(keys.entities());
        Map<String, EntityEntry> entities = StateCodec.entities(entitiesHash);
        Map<String, String> sessionSharedHash = store.hGetAll(keys.sessionShared());
        Map<String, Sourced<?>> sessionShared = StateCodec.shared(sessionSharedHash);
        if (Collections.isEmpty(sessionShared)) {
            // 复用 loadFence 已查到的会话行，不再 find
            sessionShared = new LinkedHashMap<>(conversations.loadSessionShared(row));
        }
        Map<String, String> modelCapacitiesHash = store.hGetAll(keys.modelCapacities());
        Map<String, ModelCapacity> modelCapacities = StateCodec.modelCapacities(modelCapacitiesHash);
        String defaultSelectedModel = StateCodec.defaultSelectedModel(modelCapacitiesHash);
        if (Collections.isEmpty(modelCapacities) && Objects.isNull(defaultSelectedModel)) {
            modelCapacities = new LinkedHashMap<>(conversations.loadModelCapacities(row));
            defaultSelectedModel = conversations.loadDefaultSelectedModel(row);
        }
        return new DialogueLoad(dialogue, records, entities, sessionShared, modelCapacities, defaultSelectedModel,
            dialogueFromMysql, recordsFromMysql);
    }

    /**
     * 装载活动任务（热态或冷态）；悬空或终态时清掉 activeTaskId。
     *
     * @param keys           会话 Redis key
     * @param fence          当前栅栏
     * @param conversationId 会话 id
     * @return 任务装载结果
     */
    private TaskGroupLoad loadTaskGroup(SessionKeys keys, ConversationFence fence, String conversationId) {
        TaskMetadata task = null;
        TaskGraph graph = new TaskGraph();
        TaskCheckpoint checkpoint = null;
        Map<String, Sourced<?>> shared = new LinkedHashMap<>();
        Prior prior = null;
        boolean cold = false;
        Map<String, String> taskHash = Map.of();
        String activeTaskId = fence.activeTaskId();
        if (Strings.isNotBlank(activeTaskId)) {
            TaskGroup group = hotGroup(keys, activeTaskId);
            if (Objects.isNull(group)) {
                group = coldGroup(activeTaskId);
            }
            // 活动任务标识悬空（热/冷都取不到元数据，或元数据已是终态）：清掉标识，本轮按无活动任务处理
            if (Objects.isNull(group) || TaskStatus.isTerminal(group.metadata().getStatus())) {
                log.warn("active task dangling, cleared conversationId={} taskId={} status={}", conversationId,
                    activeTaskId, Objects.isNull(group) ? null : group.metadata().getStatus());
                fence = fence.withActiveTask(null);
            } else {
                cold = group.cold();
                task = group.metadata();
                if (Strings.isBlank(task.getConversationId())) {
                    task.setConversationId(conversationId);
                }
                graph = group.graph();
                checkpoint = group.checkpoint();
                shared = group.shared();
                prior = group.prior();
                taskHash = group.taskHash();
            }
        }
        return new TaskGroupLoad(fence, task, graph, checkpoint, shared, prior, cold, taskHash);
    }

    /**
     * 热/冷装载后立即还原图中全部节点。
     *
     * @param turn  本轮视图
     * @param group 任务装载结果
     */
    private void attachTaskGroup(DefaultTurnScope turn, TaskGroupLoad group) {
        if (Objects.isNull(group.task())) {
            return;
        }
        String taskId = group.task().getTaskId();
        Map<String, String> hash = group.taskHash();
        for (TaskNode node : group.graph().getNodes()) {
            String nodeId = node.getNodeId();
            if (group.cold()) {
                attach(turn, nodeId, graphs.loadSpace(taskId, nodeId), calls.loadNodeEvidence(taskId, nodeId));
            } else {
                attach(turn, nodeId, StateCodec.space(hash.get(StateCodec.SPACE_PREFIX + nodeId)),
                    StateCodec.evidence(hash.get(StateCodec.EVIDENCE_PREFIX + nodeId)));
            }
        }
    }

    /**
     * 续期会话 key，并在中断或从 MySQL 恢复任务时规整。任务键不传给 renew，随后 flush 会整份写入并设置过期时间。
     *
     * @param turn  本轮视图
     * @param keys  会话 key
     * @param fence 续期前栅栏
     * @param cold  是否从 MySQL 恢复任务
     * @return 续期后的本轮视图
     */
    private DefaultTurnScope renewTurn(DefaultTurnScope turn, SessionKeys keys, ConversationFence fence, boolean cold) {
        String traceId = turn.traceId();
        List<KeyTtl> extra = new ArrayList<>();
        extra.add(new KeyTtl(keys.modelCapacities(), properties.getState().getConversationTtl().toMillis()));
        RenewResult renewed;
        try {
            renewed = store.renew(keys.state(), traceId, properties.getState().getConversationTtl(), keys.sessionShared(),
                extra, fence.version());
        } catch (RuntimeException e) {
            log.error("failed to load", e);
            throw new BusinessException(RuntimeErrorCode.STATE_UNAVAILABLE);
        }
        turn.replaceFence(fence.withVersion(renewed.version(), traceId));
        // 上一轮未收尾，或本轮从 MySQL 恢复：RUNNING→READY，STARTED→UNKNOWN
        if (renewed.interrupted() || cold) {
            tidyInterrupt(turn);
        }
        return turn;
    }

    /**
     * Redis 没有摘要时从会话行回填；不写 Redis，交给本轮首次 flush。
     *
     * @param hash 已读到的 state 哈希
     * @param row  会话行；可空
     * @return 摘要；没有时为 {@code null}
     */
    private @Nullable DialogueSummary summaryOf(Map<String, String> hash, @Nullable ChatConversationVo row) {
        DialogueSummary summary = DialogueSummary.read(hash);
        if (Objects.nonNull(summary) || Objects.isNull(row)) {
            return summary;
        }
        return DialogueSummary.from(row.getSummary(), row.getSummaryUntilMs(), row.getSummaryUntilMessageId());
    }

    /**
     * 热态判定：任务 Hash 同时有 {@code metadata} 与 {@code graph} 时只读 Redis。
     *
     * @param keys   会话 Redis key
     * @param taskId 活动任务 id
     * @return 热态；缺字段为 {@code null}
     */
    private @Nullable TaskGroup hotGroup(SessionKeys keys, String taskId) {
        Map<String, String> hash = store.hGetAll(keys.task(taskId));
        TaskMetadata metadata = StateCodec.metadata(hash.get(StateCodec.FIELD_METADATA));
        if (Objects.isNull(metadata)) {
            return null;
        }
        if (Strings.isBlank(metadata.getTaskId())) {
            metadata.setTaskId(taskId);
        }
        TaskGraph graph = StateCodec.graph(hash.get(StateCodec.FIELD_GRAPH));
        if (Objects.isNull(graph)) {
            return null;
        }
        TaskCheckpoint checkpoint = StateCodec.checkpoint(hash.get(StateCodec.FIELD_CHECKPOINT));
        Map<String, Sourced<?>> shared = StateCodec.taskShared(hash.get(StateCodec.FIELD_SHARED));
        Prior prior = StateCodec.prior(hash.get(StateCodec.FIELD_PRIOR));
        return new TaskGroup(metadata, graph, checkpoint, shared, prior, false, hash);
    }

    /**
     * 冷态：以 MySQL 为准整份回灌；库中无元数据时返回 {@code null}。不预先删除 Redis 旧键。
     *
     * @param taskId 活动任务 id
     * @return 冷态；MySQL 无元数据为 {@code null}
     */
    private @Nullable TaskGroup coldGroup(String taskId) {
        // 元数据 / 共享 / 前情共用一次 findInstance
        TaskInstanceVo row = tasks.findInstance(taskId);
        TaskMetadata metadata = tasks.metadataOf(row);
        if (Objects.isNull(metadata)) {
            return null;
        }
        if (Strings.isBlank(metadata.getTaskId())) {
            metadata.setTaskId(taskId);
        }
        TaskGraph mysqlGraph = graphs.load(taskId);
        if (Objects.isNull(mysqlGraph)) {
            mysqlGraph = new TaskGraph();
        }
        TaskCheckpoint checkpoint = tasks.loadCheckpoint(taskId);
        Map<String, Sourced<?>> shared = new LinkedHashMap<>(tasks.sharedOf(row));
        Prior prior = tasks.priorOf(row);
        return new TaskGroup(metadata, mysqlGraph, checkpoint, shared, prior, true, Map.of());
    }

    /**
     * 中断规整：RUNNING 节点回 READY；图中全部节点的 STARTED 证据改 UNKNOWN（不论任务状态）。
     *
     * @param turn 本轮视图
     */
    private void tidyInterrupt(DefaultTurnScope turn) {
        turn.task().ifPresent(meta -> {
            boolean running = Objects.equals(meta.getStatus(), TaskStatus.RUNNING);
            turn.graph().getNodes().forEach(node -> {
                if (running && Objects.equals(node.getStatus(), NodeStatus.RUNNING)) {
                    turn.mark(node.getNodeId(), NodeStatus.READY, null, null);
                }
                DefaultNodeScope opened = turn.nodeOrCreate(node.getNodeId());
                opened.evidence().stream()
                    .filter(head -> Objects.equals(head.status(), EvidenceStatus.STARTED))
                    .toList()
                    .forEach(head -> opened.addEvidence(head.withStatus(EvidenceStatus.UNKNOWN)));
            });
        });
    }

    /**
     * 构造节点视图并挂到本轮；证据顺序沿用调用方（冷库已按发生序，热态按 Hash 读回序）。
     *
     * @param turn     本轮视图
     * @param nodeId   节点 id
     * @param space    节点空间；可空则空空间
     * @param evidence 证据列表
     * @return 已挂上的节点视图
     */
    @SuppressWarnings("UnusedReturnValue")
    private DefaultNodeScope attach(DefaultTurnScope turn, String nodeId, @Nullable NodeSpace space,
                                    List<EvidenceHead> evidence) {
        if (Objects.isNull(space)) {
            space = new NodeSpace(Map.of(), Map.of(), Map.of(), 0, 0, List.of());
        }
        DefaultNodeScope node = new DefaultNodeScope(turn, nodeId, space.inputs(), space.outputs(), space.state(),
            evidence, space.actions(), space.rounds(), space.tokens());
        turn.attach(node);
        return node;
    }

    /**
     * 会话栅栏装载结果。
     *
     * @param hash  已读 state 哈希
     * @param row   会话行；可空
     * @param fence 栅栏
     * @author alpha
     * @since 2026/12/10
     */
    private record FenceLoad(Map<String, String> hash, @Nullable ChatConversationVo row, ConversationFence fence) {
    }

    /**
     * 对话与会话级 Hash 装载结果。
     *
     * @param dialogue              交互历史
     * @param records               任务记录
     * @param entities              实体索引
     * @param sessionShared         会话共享
     * @param modelCapacities       模型容量
     * @param defaultSelectedModel  缺省选中模型；可空
     * @param dialogueFromMysql     对话是否从 MySQL 读回
     * @param recordsFromMysql      任务记录是否从 MySQL 读回
     * @author alpha
     * @since 2026/12/10
     */
    private record DialogueLoad(List<DialogueMessage> dialogue, List<TaskRecord> records,
                                Map<String, EntityEntry> entities, Map<String, Sourced<?>> sessionShared,
                                Map<String, ModelCapacity> modelCapacities, @Nullable String defaultSelectedModel,
                                boolean dialogueFromMysql, boolean recordsFromMysql) {
    }

    /**
     * 活动任务装载结果。
     *
     * @param fence      可能已清空 activeTaskId 的栅栏
     * @param task       任务元数据；可空
     * @param graph      任务图
     * @param checkpoint 断点；可空
     * @param shared     任务共享
     * @param prior      前情；可空
     * @param cold       是否从 MySQL 恢复
     * @param taskHash   热态任务 Hash；冷态为空
     * @author alpha
     * @since 2026/12/10
     */
    private record TaskGroupLoad(ConversationFence fence, @Nullable TaskMetadata task, TaskGraph graph,
                                 @Nullable TaskCheckpoint checkpoint, Map<String, Sourced<?>> shared,
                                 @Nullable Prior prior, boolean cold, Map<String, String> taskHash) {
    }

    /**
     * 任务装载结果：热态只含 Redis 数据，冷态只含 MySQL 数据。
     *
     * @param metadata   任务元数据
     * @param graph      任务图
     * @param checkpoint 断点；可空
     * @param shared     任务共享
     * @param prior      前情；可空
     * @param cold       是否从 MySQL 恢复
     * @param taskHash   热态任务 Hash；冷态为空
     * @author alpha
     * @since 2026/11/22
     */
    private record TaskGroup(TaskMetadata metadata, TaskGraph graph, @Nullable TaskCheckpoint checkpoint,
                             Map<String, Sourced<?>> shared, @Nullable Prior prior, boolean cold,
                             Map<String, String> taskHash) {

    }
}

