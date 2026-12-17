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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 从热态和冷存储重建一次请求的会话视图。
 *
 * <p>任务组按哨兵定组：元数据与图都在且组内 key 完整时只读 Redis（热组）；
 * 否则整组以 MySQL 为准（冷组），并删除 Redis 残留。会话级 key 仍按缺失回落。
 * 旧 {@code lastTraceId} 非空或本轮为冷组时做中断规整。</p>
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
     * 节点空间编解码（含溢出还原）。
     */
    private final SpaceCodec spaces;

    /**
     * 任务组 TTL 与续期。
     */
    private final GroupTtl groupTtl;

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
     * @param spaces        节点空间编解码
     * @param groupTtl      任务组 TTL
     * @param properties    TTL 与窗口配置
     * @param mediaSupport  媒体支持
     */
    public TurnSessionHydrate(StateStore store, ConversationRepository conversations, TaskRepository tasks,
                              GraphRepository graphs, CallRepository calls, SpaceCodec spaces, GroupTtl groupTtl,
                              RuntimeProperties properties, TurnMediaSupport mediaSupport) {
        this.store = store;
        this.conversations = conversations;
        this.tasks = tasks;
        this.graphs = graphs;
        this.calls = calls;
        this.spaces = spaces;
        this.groupTtl = groupTtl;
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
        Long user = owner.userId();
        if (Objects.isNull(organ) || Objects.isNull(user)) {
            throw new BusinessException(RuntimeErrorCode.STATE_UNAVAILABLE);
        }

        String organId = Long.toString(organ);
        String userId = Long.toString(user);
        String traceId = RuntimeUtils.requireTraceId();
        String conversationId = request.getConversationId();
        SessionKeys keys = new SessionKeys(organId, conversationId);
        FenceLoad fenceLoad = loadFence(keys, conversationId, userId, owner);
        String titleHint = Strings.isNotBlank(request.getTitle()) ? request.getTitle() : request.getUserInput();
        String createdTitle = Objects.isNull(fenceLoad.row())
            ? conversations.create(conversationId, user, titleHint)
            : null;
        DialogueLoad dialogueLoad = loadDialogue(keys, conversationId, fenceLoad.row());
        // 热态 / 冷态都只在本轮开始回填一次，后续意图、规划、ReAct、目标证据与看图提问共用
        mediaSupport.hydrateGenerationFields(dialogueLoad.dialogue(), DialogueMessage::getAttachments,
            DialogueMessage::setAttachments);
        TaskGroupLoad groupLoad = loadTaskGroup(keys, fenceLoad.fence(), conversationId);
        ConversationFence fence = groupLoad.fence();
        DefaultTurnScope turn = new DefaultTurnScope(organ, user, traceId, fence, dialogueLoad.dialogue(),
            dialogueLoad.records(), dialogueLoad.entities(), groupLoad.task(), groupLoad.graph(),
            groupLoad.checkpoint(), groupLoad.shared(), groupLoad.prior(), dialogueLoad.sessionShared(),
            properties.getState().getDialogueMax(), properties.getAttachment().getMaxPerTurn(),
            properties.getAttachment().getMaxChars());
        turn.restoreModelCapacities(dialogueLoad.modelCapacities(), dialogueLoad.defaultSelectedModel());
        turn.rememberSummary(summaryOf(fenceLoad.hash(), fenceLoad.row()));
        turn.markCreated(createdTitle);
        seedSession(turn, keys, dialogueLoad.entitiesHash(), dialogueLoad.sessionSharedHash(),
            dialogueLoad.modelCapacitiesHash());
        attachTaskGroup(turn, keys, groupLoad);
        return renewTurn(turn, keys, fence, groupLoad.cold());
    }

    /**
     * 读会话栅栏：Redis state + 会话行回灌 userId / version / activeTaskId。
     *
     * @param keys           会话 Redis key
     * @param conversationId 会话 id
     * @param userId         当前用户 id 文本
     * @param owner          会话归属
     * @return 栅栏装载结果
     */
    private FenceLoad loadFence(SessionKeys keys, String conversationId, String userId, ConversationOwner owner) {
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
            fence = fence.withUser(userId);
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
        if (Collections.isEmpty(dialogue)) {
            dialogue = conversations.loadDialogue(conversationId, dialogueMax);
        }
        List<TaskRecord> records = StateCodec.records(
            store.lRange(keys.records(), 0, properties.getState().getRecordsMax() - 1L));
        if (Collections.isEmpty(records)) {
            records = tasks.loadRecords(conversationId, properties.getState().getRecordsMax());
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
            entitiesHash, sessionSharedHash, modelCapacitiesHash);
    }

    /**
     * 装载活动任务组（热或冷）；悬空或终态时清掉 activeTaskId。
     *
     * @param keys           会话 Redis key
     * @param fence          当前栅栏
     * @param conversationId 会话 id
     * @return 任务组装载结果
     */
    private TaskGroupLoad loadTaskGroup(SessionKeys keys, ConversationFence fence, String conversationId) {
        TaskMetadata task = null;
        TaskGraph graph = new TaskGraph();
        TaskCheckpoint checkpoint = null;
        Map<String, Sourced<?>> shared = new LinkedHashMap<>();
        Prior prior = null;
        boolean cold = false;
        String coldTaskId = null;
        TaskGroup hotLoaded = null;
        String activeTaskId = fence.activeTaskId();
        if (Strings.isNotBlank(activeTaskId)) {
            TaskGroup group = hotGroup(keys, activeTaskId);
            if (Objects.isNull(group)) {
                group = coldGroup(keys, activeTaskId);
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
                if (cold) {
                    coldTaskId = task.getTaskId();
                } else {
                    hotLoaded = group;
                }
            }
        }
        return new TaskGroupLoad(fence, task, graph, checkpoint, shared, prior, cold, coldTaskId, hotLoaded);
    }

    /**
     * 热组登记校验节点；冷组挂上全部节点空间。
     *
     * @param turn  本轮视图
     * @param keys  会话 key
     * @param group 任务组装载结果
     */
    private void attachTaskGroup(DefaultTurnScope turn, SessionKeys keys, TaskGroupLoad group) {
        TaskGroup hotLoaded = group.hotLoaded();
        // 热组：记下加载时已校验的节点，轮中 key 缺失即视为淘汰；并用 hotGroup 已读数据登记
        if (Objects.nonNull(hotLoaded)) {
            List<String> verifiedIds = new ArrayList<>();
            for (TaskNode node : group.graph().getNodes()) {
                verifiedIds.add(node.getNodeId());
            }
            turn.markVerified(verifiedIds);
            seedHotGroup(turn, keys, hotLoaded.metadata().getTaskId(), hotLoaded);
        }
        String coldTaskId = group.coldTaskId();
        // 冷组：图中全部节点立即从 MySQL 挂上，供本轮 begin flush 整组写回
        if (Strings.isNotBlank(coldTaskId)) {
            for (TaskNode node : group.graph().getNodes()) {
                String nodeId = node.getNodeId();
                attach(turn, nodeId, graphs.loadSpace(coldTaskId, nodeId), calls.loadNodeEvidence(coldTaskId, nodeId));
            }
        }
    }

    /**
     * 续期会话与任务组，并在中断或冷组时规整。
     *
     * @param turn  本轮视图
     * @param keys  会话 key
     * @param fence 续期前栅栏
     * @param cold  是否冷组
     * @return 续期后的本轮视图
     */
    private DefaultTurnScope renewTurn(DefaultTurnScope turn, SessionKeys keys, ConversationFence fence, boolean cold) {
        String traceId = turn.traceId();
        List<KeyTtl> extra = new ArrayList<>(groupTtl.renewals(keys, turn, groupTtl.of(turn.task().orElse(null))));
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
        // 上一轮未收尾，或本轮冷组：RUNNING→READY，STARTED→UNKNOWN
        if (renewed.interrupted() || cold) {
            tidyInterrupt(turn, keys);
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
     * 热组判定：哨兵与图都在，且组内 key 全部存在；通过则只读 Redis。
     *
     * @param keys   会话 Redis key
     * @param taskId 活动任务 id
     * @return 热组；不完整为 {@code null}
     */
    private @Nullable TaskGroup hotGroup(SessionKeys keys, String taskId) {
        Map<String, String> metadataHash = store.hGetAll(keys.metadata(taskId));
        TaskMetadata metadata = StateCodec.metadata(metadataHash);
        if (Objects.isNull(metadata)) {
            return null;
        }
        if (Strings.isBlank(metadata.getTaskId())) {
            metadata.setTaskId(taskId);
        }
        Map<String, String> graphHash = store.hGetAll(keys.graph(taskId));
        TaskGraph graph = StateCodec.graph(graphHash);
        if (Objects.isNull(graph)) {
            return null;
        }
        List<String> groupKeys = keys.group(taskId, graph);
        if (store.countExisting(groupKeys) != groupKeys.size()) {
            return null;
        }
        String checkpointRaw = store.get(keys.checkpoint(taskId));
        Map<String, String> sharedHash = store.hGetAll(keys.shared(taskId));
        String priorRaw = store.get(keys.prior(taskId));
        TaskCheckpoint checkpoint = StateCodec.checkpoint(checkpointRaw);
        Map<String, Sourced<?>> shared = StateCodec.shared(sharedHash);
        Prior prior = StateCodec.prior(priorRaw);
        return new TaskGroup(metadata, graph, checkpoint, shared, prior, false, metadataHash, graphHash, sharedHash,
            checkpointRaw, priorRaw);
    }

    /**
     * 冷组：以 MySQL 为准，删除 Redis 残留后整组回灌；库中无元数据时返回 {@code null}。
     *
     * @param keys   会话 Redis key
     * @param taskId 活动任务 id
     * @return 冷组；MySQL 无元数据为 {@code null}
     */
    private @Nullable TaskGroup coldGroup(SessionKeys keys, String taskId) {
        // 元数据 / 共享 / 前情共用一次 findInstance
        TaskInstanceVo row = tasks.findInstance(taskId);
        TaskMetadata metadata = tasks.metadataOf(row);
        if (Objects.isNull(metadata)) {
            return null;
        }
        if (Strings.isBlank(metadata.getTaskId())) {
            metadata.setTaskId(taskId);
        }
        TaskGraph redisGraph = StateCodec.graph(store.hGetAll(keys.graph(taskId)));
        TaskGraph mysqlGraph = graphs.load(taskId);
        if (Objects.isNull(mysqlGraph)) {
            mysqlGraph = new TaskGraph();
        }
        // 残留 key 按 Redis 图与 MySQL 图节点并集删除，避免旧字段混入
        store.del(keys.group(taskId, unionGraph(redisGraph, mysqlGraph)).toArray(String[]::new));
        TaskCheckpoint checkpoint = tasks.loadCheckpoint(taskId);
        Map<String, Sourced<?>> shared = new LinkedHashMap<>(tasks.sharedOf(row));
        Prior prior = tasks.priorOf(row);
        return new TaskGroup(metadata, mysqlGraph, checkpoint, shared, prior, true, Map.of(), Map.of(), Map.of(), null,
            null);
    }

    /**
     * Redis 图与 MySQL 图的节点并集（仅用于生成待删 key）。
     *
     * @param redis Redis 中的图；可空
     * @param mysql MySQL 中的图
     * @return 并集图
     */
    private static TaskGraph unionGraph(@Nullable TaskGraph redis, TaskGraph mysql) {
        TaskGraph union = new TaskGraph();
        Set<String> seen = new HashSet<>();
        List<TaskNode> nodes = new ArrayList<>();
        appendUnique(nodes, seen, redis);
        appendUnique(nodes, seen, mysql);
        union.setNodes(nodes);
        return union;
    }

    /**
     * 把来源图中尚未见过的节点追加到列表。
     *
     * @param nodes  目标列表
     * @param seen   已收录的 nodeId
     * @param source 来源图；可空
     */
    private static void appendUnique(List<TaskNode> nodes, Set<String> seen, @Nullable TaskGraph source) {
        if (Objects.isNull(source)) {
            return;
        }
        List<TaskNode> sourceNodes = source.getNodes();
        for (TaskNode node : sourceNodes) {
            if (seen.add(node.getNodeId())) {
                nodes.add(node);
            }
        }
    }

    /**
     * 中断规整：RUNNING 节点回 READY；图中全部节点的 STARTED 证据改 UNKNOWN（不论任务状态）。
     *
     * @param turn 本轮视图
     * @param keys Redis key
     */
    private void tidyInterrupt(DefaultTurnScope turn, SessionKeys keys) {
        turn.task().ifPresent(meta -> {
            boolean running = Objects.equals(meta.getStatus(), TaskStatus.RUNNING);
            turn.graph().getNodes().forEach(node -> {
                if (running && Objects.equals(node.getStatus(), NodeStatus.RUNNING)) {
                    turn.mark(node.getNodeId(), NodeStatus.READY, null, null);
                }
                DefaultNodeScope opened = openSpace(turn, keys, node.getNodeId());
                opened.evidence().stream()
                    .filter(head -> Objects.equals(head.status(), EvidenceStatus.STARTED))
                    .toList()
                    .forEach(head -> opened.addEvidence(head.withStatus(EvidenceStatus.UNKNOWN)));
            });
        });
    }

    /**
     * 打开节点空间（hydrate / Facade.open 共用）。热路径只读 Redis；
     * 已校验节点 key 缺失抛 {@code STATE_UNAVAILABLE}，本轮新建节点返回空视图。
     *
     * @param turn   本轮
     * @param keys   key
     * @param nodeId 节点 id
     * @return 节点视图
     */
    public DefaultNodeScope openSpace(DefaultTurnScope turn, SessionKeys keys, String nodeId) {
        return turn.node(nodeId).orElseGet(() -> {
            String taskId = turn.task().map(TaskMetadata::getTaskId).orElse(null);
            if (Strings.isBlank(taskId)) {
                return attach(turn, nodeId, null, List.of());
            }
            Map<String, String> spaceHash = store.hGetAll(keys.space(taskId, nodeId));
            Map<String, String> evidenceHash = store.hGetAll(keys.evidence(taskId, nodeId));
            if (Collections.isEmpty(spaceHash) || Collections.isEmpty(evidenceHash)) {
                // 已校验节点：轮中淘汰；否则为本轮新建节点，返回空视图
                if (turn.verified(nodeId)) {
                    throw new BusinessException(RuntimeErrorCode.STATE_UNAVAILABLE);
                }
                return attach(turn, nodeId, null, List.of());
            }
            NodeSpace space = spaces.decode(spaceHash);
            DefaultNodeScope node = attach(turn, nodeId, space, StateCodec.evidence(evidenceHash));
            // 热组按需打开：按溢出还原后的口径登记，与 flush 对比溢出前内容一致
            turn.ledger().seedHash(keys.space(taskId, nodeId), spaces.expanded(spaceHash));
            turn.ledger().seedHash(keys.evidence(taskId, nodeId), evidenceHash);
            return node;
        });
    }

    /**
     * 登记会话级已确认内容：实体、会话共享与模型容量；栅栏不登记（每次 flush 全量写）。
     *
     * @param turn                 本轮
     * @param keys                 key
     * @param entitiesHash         读到的实体 Hash
     * @param sessionSharedHash    读到的会话共享 Hash
     * @param modelCapacitiesHash  读到的模型容量 Hash
     */
    private static void seedSession(DefaultTurnScope turn, SessionKeys keys, Map<String, String> entitiesHash,
                                    Map<String, String> sessionSharedHash, Map<String, String> modelCapacitiesHash) {
        turn.ledger().seedHash(keys.entities(), entitiesHash);
        turn.ledger().seedHash(keys.sessionShared(), sessionSharedHash);
        turn.ledger().seedHash(keys.modelCapacities(), modelCapacitiesHash);
    }

    /**
     * 登记热组已确认内容：元数据、图、任务共享、断点、前情；写索引与节点只在打开时登记。
     *
     * @param turn   本轮
     * @param keys   key
     * @param taskId 任务 id
     * @param group  hotGroup 已读到的原始数据
     */
    private static void seedHotGroup(DefaultTurnScope turn, SessionKeys keys, String taskId, TaskGroup group) {
        FlushLedger ledger = turn.ledger();
        ledger.seedHash(keys.metadata(taskId), group.metadataHash());
        ledger.seedHash(keys.graph(taskId), group.graphHash());
        ledger.seedHash(keys.shared(taskId), group.sharedHash());
        ledger.seedString(keys.checkpoint(taskId), group.checkpointRaw());
        ledger.seedString(keys.prior(taskId), group.priorRaw());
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
     * @param entitiesHash          实体 Hash 原文
     * @param sessionSharedHash     会话共享 Hash 原文
     * @param modelCapacitiesHash   模型容量 Hash 原文
     * @author alpha
     * @since 2026/12/10
     */
    private record DialogueLoad(List<DialogueMessage> dialogue, List<TaskRecord> records,
                                Map<String, EntityEntry> entities, Map<String, Sourced<?>> sessionShared,
                                Map<String, ModelCapacity> modelCapacities, @Nullable String defaultSelectedModel,
                                Map<String, String> entitiesHash, Map<String, String> sessionSharedHash,
                                Map<String, String> modelCapacitiesHash) {
    }

    /**
     * 活动任务组装载结果。
     *
     * @param fence      可能已清空 activeTaskId 的栅栏
     * @param task       任务元数据；可空
     * @param graph      任务图
     * @param checkpoint 断点；可空
     * @param shared     任务共享
     * @param prior      前情；可空
     * @param cold       是否冷组
     * @param coldTaskId 冷组任务 id；可空
     * @param hotLoaded  热组原始数据；可空
     * @author alpha
     * @since 2026/12/10
     */
    private record TaskGroupLoad(ConversationFence fence, @Nullable TaskMetadata task, TaskGraph graph,
                                 @Nullable TaskCheckpoint checkpoint, Map<String, Sourced<?>> shared,
                                 @Nullable Prior prior, boolean cold, @Nullable String coldTaskId,
                                 @Nullable TaskGroup hotLoaded) {
    }

    /**
     * 任务组装载结果：热组只含 Redis 数据，冷组只含 MySQL 数据。
     *
     * @param metadata      任务元数据
     * @param graph         任务图
     * @param checkpoint    断点；可空
     * @param shared        任务共享
     * @param prior         前情；可空
     * @param cold          是否冷组
     * @param metadataHash  热组读到的元数据 Hash；冷组为空
     * @param graphHash     热组读到的图 Hash；冷组为空
     * @param sharedHash    热组读到的任务共享 Hash；冷组为空
     * @param checkpointRaw 热组读到的断点原文；冷组为 null
     * @param priorRaw      热组读到的前情原文；冷组为 null
     * @author alpha
     * @since 2026/11/22
     */
    private record TaskGroup(TaskMetadata metadata, TaskGraph graph, @Nullable TaskCheckpoint checkpoint,
                             Map<String, Sourced<?>> shared, @Nullable Prior prior, boolean cold,
                             Map<String, String> metadataHash, Map<String, String> graphHash,
                             Map<String, String> sharedHash, @Nullable String checkpointRaw,
                             @Nullable String priorRaw) {

    }
}

