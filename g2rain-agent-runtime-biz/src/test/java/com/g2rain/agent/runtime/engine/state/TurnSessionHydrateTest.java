package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.MessageType;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.NodeSpace;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.store.FlushOp;
import com.g2rain.agent.runtime.engine.state.repo.CallRepository;
import com.g2rain.agent.runtime.engine.state.repo.ConversationRepository;
import com.g2rain.agent.runtime.engine.state.repo.GraphRepository;
import com.g2rain.agent.runtime.engine.state.repo.TaskRepository;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.vo.ChatConversationVo;
import com.g2rain.agent.runtime.vo.TaskInstanceVo;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 任务 Hash 装载、MySQL 恢复与中断规整。
 *
 * @author alpha
 * @since 2026/11/22
 */
@ExtendWith(MockitoExtension.class)
class TurnSessionHydrateTest {

    private static final JsonCodec JSON = JsonCodecFactory.instance();

    private static final long ORGAN = 10001L;

    private static final long USER = 20002L;

    private static final long VISITOR = 30003L;

    private static final String CONV = "conv-1";

    private static final String TASK = "task-1";

    private static final String TRACE = "trace-now";

    private static final String NODE_A = "node-a";

    private static final String NODE_B = "node-b";

    @Mock
    private ConversationRepository conversations;

    @Mock
    private TaskRepository tasks;

    @Mock
    private GraphRepository graphs;

    @Mock
    private CallRepository calls;

    @Mock
    private TurnMediaSupport mediaSupport;

    private MemoryStateStore store;

    private SessionKeys keys;

    private TurnSessionHydrate hydrate;

    private TurnFlushPlan flushPlan;

    @BeforeEach
    void setUp() {
        store = new MemoryStateStore();
        keys = new SessionKeys(Long.toString(ORGAN), CONV);
        RuntimeProperties properties = new RuntimeProperties();
        hydrate = new TurnSessionHydrate(store, conversations, tasks, graphs, calls, properties, mediaSupport);
        flushPlan = new TurnFlushPlan(store, properties);
        ChatConversationVo row = new ChatConversationVo();
        row.setUserId(USER);
        row.setActiveTaskId(TASK);
        row.setStateVersion(1L);
        lenient().when(conversations.find(CONV)).thenReturn(row);
        lenient().when(conversations.loadDialogue(anyString(), anyInt())).thenReturn(List.of());
        lenient().when(conversations.loadSessionShared(org.mockito.ArgumentMatchers.any())).thenReturn(Map.of());
        lenient().when(tasks.loadRecords(anyString(), anyInt())).thenReturn(List.of());
    }

    /**
     * 热态会话：前一轮视频附件本轮开始回填 READY 与 fileId；持久化 JSON 不含派生字段。
     */
    @Test
    void hotDialogue_generationAttachment_hydratedAndPersistOmitsDerived() {
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);
        DialogueMessage prior = new DialogueMessage(DialogueRole.AGENT, "已提交");
        prior.setMessageId("m-video");
        prior.setType(MessageType.AGENT_REPLY);
        prior.setAttachments(List.of(new Attachment(AttachmentType.VIDEO, "", "", null, 55L, null)));
        assertThat(store.flush(keys.state(), 1L, List.of(
            FlushOp.lpushTrim(keys.dialogue(), StateCodec.message(prior), 60)))).isTrue();
        doAnswer(invocation -> {
            List<DialogueMessage> items = invocation.getArgument(0);
            Function<DialogueMessage, List<Attachment>> getter = invocation.getArgument(1);
            BiConsumer<DialogueMessage, List<Attachment>> setter = invocation.getArgument(2);
            for (DialogueMessage item : items) {
                List<Attachment> attachments = getter.apply(item);
                if (Objects.isNull(attachments) || attachments.isEmpty()) {
                    continue;
                }
                List<Attachment> next = new ArrayList<>(attachments.size());
                for (Attachment attachment : attachments) {
                    if (Objects.equals(attachment.generationId(), 55L)) {
                        next.add(new Attachment(attachment.type(), attachment.title(), attachment.content(),
                            900L, 55L, AttachmentStatus.READY));
                    } else {
                        next.add(attachment);
                    }
                }
                setter.accept(item, List.copyOf(next));
            }
            return null;
        }).when(mediaSupport).hydrateGenerationFields(any(), any(), any());

        DefaultTurnScope turn = load();

        verify(mediaSupport).hydrateGenerationFields(any(), any(), any());
        Attachment hydrated = turn.allDialogue().getFirst().getAttachments().getFirst();
        assertThat(hydrated.status()).isEqualTo(AttachmentStatus.READY);
        assertThat(hydrated.fileId()).isEqualTo(900L);
        String persisted = StateCodec.attachmentsJson(List.of(
            new Attachment(AttachmentType.VIDEO, "", "", 900L, 55L, AttachmentStatus.READY)));
        assertThat(persisted).contains("\"generationId\":55");
        assertThat(persisted).doesNotContain("\"status\"");
        assertThat(persisted).doesNotContain("\"fileId\"");
    }

    /** 热态缺断点字段，不回落 MySQL。 */
    @Test
    void hotTaskMissingCheckpoint_skipsMysql() {
        TaskCheckpoint mysqlCheckpoint = new TaskCheckpoint();
        mysqlCheckpoint.setCheckpointId("cp-mysql");
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);
        lenient().when(tasks.loadCheckpoint(TASK)).thenReturn(mysqlCheckpoint);

        DefaultTurnScope turn = load();

        assertThat(turn.checkpoint()).isEmpty();
        verify(tasks, never()).loadCheckpoint(TASK);
    }

    /** 热态缺共享与前情字段，不回落 MySQL。 */
    @Test
    void hotTaskMissingSharedAndPrior_skipsMysql() {
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);
        lenient().when(tasks.loadShared(TASK)).thenReturn(Map.of("k", sourced("v")));
        lenient().when(tasks.loadPrior(TASK)).thenReturn(new Prior(List.of(), Map.of()));

        DefaultTurnScope turn = load();

        assertThat(turn.shared()).isEmpty();
        assertThat(turn.prior()).isEmpty();
        verify(tasks, never()).loadShared(TASK);
        verify(tasks, never()).loadPrior(TASK);
    }

    /** 热态装载立即还原全部节点；缺空间字段的节点为空，不回落 MySQL。 */
    @Test
    void hotTask_attachesAllNodes_skipsMysqlSpace() {
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);
        lenient().when(graphs.loadSpace(TASK, NODE_A))
            .thenReturn(new NodeSpace(Map.of(), Map.of(), Map.of("x", 1), 1, 0, List.of()));
        lenient().when(calls.loadNodeEvidence(TASK, NODE_A)).thenReturn(List.of(startedEvidence("e-mysql", 1)));

        DefaultTurnScope turn = load();

        assertThat(turn.nodes().keySet()).containsExactlyInAnyOrder(NODE_A, NODE_B);
        assertThat(turn.node(NODE_A).orElseThrow().inputs()).isEmpty();
        assertThat(turn.node(NODE_A).orElseThrow().evidence()).isEmpty();
        verify(graphs, never()).loadSpace(TASK, NODE_A);
        verify(calls, never()).loadNodeEvidence(TASK, NODE_A);
    }

    /** 任务 Hash 缺失时从 MySQL 恢复，写入后下一轮直接从 Redis 读取。 */
    @Test
    void missingTaskHash_restoresFromMysql_thenHot() {
        seedFence(null);
        stubColdRestore(graph(NODE_A, NODE_B), Map.of("k", sourced("from-mysql")), null);

        DefaultTurnScope first = load();
        flushPlan.finish(first, Map.of());
        clearInvocations(tasks, graphs, calls);

        DefaultTurnScope second = load();

        assertThat(second.shared()).containsKey("k");
        assertThat(second.shared().get("k").value()).isEqualTo("from-mysql");
        assertThat(second.nodes().keySet()).containsExactlyInAnyOrder(NODE_A, NODE_B);
        verify(tasks, never()).findInstance(TASK);
        verify(graphs, never()).load(TASK);
    }

    /** 缺少 metadata 时从 MySQL 恢复。 */
    @Test
    void missingMetadata_restoresFromMysql() {
        seedFence(null);
        store.hset(keys.task(TASK), StateCodec.FIELD_GRAPH, JSON.obj2str(graph(NODE_A)));
        stubColdRestore(graph(NODE_A), Map.of(), null);

        DefaultTurnScope turn = load();

        assertThat(turn.task()).isPresent();
        assertThat(turn.task().orElseThrow().getTaskId()).isEqualTo(TASK);
        verify(tasks).findInstance(TASK);
    }

    /** 缺少 graph 时从 MySQL 恢复。 */
    @Test
    void missingGraph_restoresFromMysql() {
        seedFence(null);
        store.hset(keys.task(TASK), StateCodec.FIELD_METADATA, JSON.obj2str(metadata(TaskStatus.RUNNING)));
        stubColdRestore(graph(NODE_A), Map.of(), null);

        DefaultTurnScope turn = load();

        assertThat(turn.graph().getNodes()).extracting(TaskNode::getNodeId).containsExactly(NODE_A);
        verify(graphs).load(TASK);
    }

    /** 图中有从未执行过的节点时，可以正常读入，节点为空。 */
    @Test
    void hotTask_neverExecutedNode_loadsEmpty() {
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);

        DefaultTurnScope turn = load();

        DefaultNodeScope unused = turn.node(NODE_B).orElseThrow();
        assertThat(unused.inputs()).isEmpty();
        assertThat(unused.outputs()).isEmpty();
        assertThat(unused.evidence()).isEmpty();
        assertThat(unused.rounds()).isZero();
    }

    /** 冷态 SUSPENDED + STARTED 证据 → UNKNOWN（lastTraceId 为空）。 */
    @Test
    void coldSuspendedStarted_becomesUnknown() {
        seedFence(null);
        stubColdTask(metadata(TaskStatus.SUSPENDED), Map.of(), null);
        when(graphs.load(TASK)).thenReturn(graph(NODE_A));
        when(tasks.loadCheckpoint(TASK)).thenReturn(null);
        when(graphs.loadSpace(TASK, NODE_A)).thenReturn(null);
        when(calls.loadNodeEvidence(TASK, NODE_A)).thenReturn(List.of(startedEvidence("e1", 1)));

        DefaultTurnScope turn = load();

        assertThat(turn.node(NODE_A).orElseThrow().evidence())
            .extracting(EvidenceHead::status)
            .containsExactly(EvidenceStatus.UNKNOWN);
    }

    /** 冷态 RUNNING + RUNNING 节点 + STARTED → READY / UNKNOWN。 */
    @Test
    void coldRunningInterrupted_tidyNodesAndEvidence() {
        seedFence("old-trace");
        TaskNode running = node(NODE_A, NodeStatus.RUNNING);
        TaskGraph mysqlGraph = new TaskGraph();
        mysqlGraph.setNodes(List.of(running));
        stubColdTask(metadata(TaskStatus.RUNNING), Map.of(), null);
        when(graphs.load(TASK)).thenReturn(mysqlGraph);
        when(tasks.loadCheckpoint(TASK)).thenReturn(null);
        when(graphs.loadSpace(TASK, NODE_A)).thenReturn(null);
        when(calls.loadNodeEvidence(TASK, NODE_A)).thenReturn(List.of(startedEvidence("e1", 1)));

        DefaultTurnScope turn = load();

        assertThat(turn.graph().find(NODE_A).getStatus()).isEqualTo(NodeStatus.READY);
        assertThat(turn.node(NODE_A).orElseThrow().evidence())
            .extracting(EvidenceHead::status)
            .containsExactly(EvidenceStatus.UNKNOWN);
    }

    /** 热态中断且任务 SUSPENDED，Redis STARTED → UNKNOWN。 */
    @Test
    void hotInterruptedSuspended_startedBecomesUnknown() {
        seedHotTask(TaskStatus.SUSPENDED, null, null, List.of(startedEvidence("e1", 1)), true);

        DefaultTurnScope turn = load();

        assertThat(turn.node(NODE_A).orElseThrow().evidence())
            .extracting(EvidenceHead::status)
            .containsExactly(EvidenceStatus.UNKNOWN);
    }

    /** 热态未中断，不规整；节点已全部挂上。 */
    @Test
    void hotUninterrupted_skipsTidy() {
        seedHotTask(TaskStatus.RUNNING, null, null, List.of(startedEvidence("e1", 1)), false);

        DefaultTurnScope turn = load();

        assertThat(turn.nodes().keySet()).containsExactlyInAnyOrder(NODE_A, NODE_B);
        assertThat(turn.node(NODE_A).orElseThrow().evidence())
            .extracting(EvidenceHead::status)
            .containsExactly(EvidenceStatus.STARTED);
        assertThat(turn.graph().find(NODE_A).getStatus()).isEqualTo(NodeStatus.READY);
    }

    /** 冷态且 MySQL 无元数据 → 清空活动任务。 */
    @Test
    void coldMissingMysqlMetadata_clearsActiveTask() {
        seedFence(null);
        when(tasks.findInstance(TASK)).thenReturn(null);
        when(tasks.metadataOf(null)).thenReturn(null);

        DefaultTurnScope turn = load();

        assertThat(turn.conversation().activeTaskId()).isNull();
        assertThat(turn.task()).isEmpty();
    }

    /** 热态元数据为终态 → 清空 activeTaskId，无活动任务。 */
    @Test
    void load_hotTerminal_clearsActiveTask() {
        seedHotTask(TaskStatus.SUCCEEDED, null, null, null, false);

        DefaultTurnScope turn = load();

        assertThat(turn.conversation().activeTaskId()).isNull();
        assertThat(turn.task()).isEmpty();
    }

    /**
     * 任务结束后先写 Redis（终态），收尾 flush 失败留下 activeTaskId：
     * 下一轮读到已结束状态，清空当前任务，不会重新执行。
     */
    @Test
    void apply_terminalThenFinishSkipped_nextLoadClearsActiveTask() {
        DefaultTurnScope ending = TurnScopes.create(ORGAN, USER, TRACE,
            new ConversationFence(CONV, Long.toString(USER), TASK, 1L, TRACE, System.currentTimeMillis()),
            List.of(), List.of(), new LinkedHashMap<>(), metadata(TaskStatus.SUCCEEDED), graph(NODE_A),
            null, new LinkedHashMap<>(), null, new LinkedHashMap<>(), 60);
        ending.nodeOrCreate(NODE_A);
        store.hset(keys.state(), "version", "1");
        flushPlan.apply(ending);

        assertThat(StateCodec.metadata(store.hGetAll(keys.task(TASK)).get(StateCodec.FIELD_METADATA)).getStatus())
            .isEqualTo(TaskStatus.SUCCEEDED);

        DefaultTurnScope next = load();

        assertThat(next.conversation().activeTaskId()).isNull();
        assertThat(next.task()).isEmpty();
    }

    /** 冷态 MySQL 元数据为终态 → 同热态终态。 */
    @Test
    void load_coldTerminal_clearsActiveTask() {
        seedFence(null);
        stubColdTask(metadata(TaskStatus.SUCCEEDED), Map.of(), null);
        when(graphs.load(TASK)).thenReturn(graph(NODE_A));
        when(tasks.loadCheckpoint(TASK)).thenReturn(null);

        DefaultTurnScope turn = load();

        assertThat(turn.conversation().activeTaskId()).isNull();
        assertThat(turn.task()).isEmpty();
    }

    /** 冷装载：会话栅栏、任务共享、节点空间均从 MySQL 回填。 */
    @Test
    void coldLoad_restoresSessionTaskAndNodeSpace() {
        seedFence(null);
        NodeSpace mysqlSpace = new NodeSpace(Map.of(),
            Map.of("body", sourced("from-mysql")), Map.of(), 2, 3L, List.of());
        stubColdTask(metadata(TaskStatus.RUNNING), Map.of("shared", sourced("s1")), null);
        when(graphs.load(TASK)).thenReturn(graph(NODE_A));
        when(tasks.loadCheckpoint(TASK)).thenReturn(null);
        when(graphs.loadSpace(TASK, NODE_A)).thenReturn(mysqlSpace);
        when(calls.loadNodeEvidence(TASK, NODE_A)).thenReturn(List.of());

        DefaultTurnScope turn = load();

        assertThat(turn.conversation().activeTaskId()).isEqualTo(TASK);
        assertThat(turn.shared()).containsKey("shared");
        assertThat(turn.shared().get("shared").value()).isEqualTo("s1");
        DefaultNodeScope node = turn.node(NODE_A).orElseThrow();
        assertThat(node.outputs().get("body").value()).isEqualTo("from-mysql");
        assertThat(node.rounds()).isEqualTo(2);
        assertThat(node.tokens()).isEqualTo(3L);
    }

    /** F6：对话从 MySQL 读回后，下一轮从 Redis 读到的是完整内容。 */
    @Test
    void dialogueFromMysql_nextTurnReadsFullHistory() {
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);
        DialogueMessage first = message("m1", "第一句");
        DialogueMessage second = message("m2", "第二句");
        when(conversations.loadDialogue(CONV, 60)).thenReturn(List.of(first, second));

        DefaultTurnScope loaded = load();
        flushPlan.apply(loaded);
        store.evict(keys.dialogue());
        // 模拟过期后再从 MySQL 读回
        when(conversations.loadDialogue(CONV, 60)).thenReturn(List.of(first, second));
        DefaultTurnScope restored = load();
        flushPlan.apply(restored);
        clearInvocations(conversations);

        DefaultTurnScope next = load();

        assertThat(next.allDialogue()).extracting(DialogueMessage::getMessageId).containsExactly("m1", "m2");
        verify(conversations, never()).loadDialogue(eq(CONV), anyInt());
    }

    /** F6：任务记录从 MySQL 读回后，下一轮从 Redis 读到的是完整内容。 */
    @Test
    void recordsFromMysql_nextTurnReadsFullHistory() {
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);
        TaskRecord older = recordOf("task-old");
        TaskRecord newer = recordOf("task-new");
        when(tasks.loadRecords(CONV, 20)).thenReturn(List.of(older, newer));

        DefaultTurnScope loaded = load();
        flushPlan.apply(loaded);
        store.evict(keys.records());
        when(tasks.loadRecords(CONV, 20)).thenReturn(List.of(older, newer));
        DefaultTurnScope restored = load();
        flushPlan.apply(restored);
        clearInvocations(tasks);

        DefaultTurnScope next = load();

        assertThat(next.records()).extracting(TaskRecord::taskId).containsExactly("task-old", "task-new");
        verify(tasks, never()).loadRecords(eq(CONV), anyInt());
    }

    @Test
    void employeeCanContinueVisitorConversationWithoutChangingOwner() {
        ChatConversationVo row = new ChatConversationVo();
        row.setUserId(VISITOR);
        row.setStateVersion(0L);
        when(conversations.find(CONV)).thenReturn(row);

        DefaultTurnScope turn = load(VISITOR);
        flushPlan.apply(turn);

        String storedOwnerId = JSON.str2obj(store.hGetAll(keys.state()).get("userId"), String.class);
        assertThat(turn.conversation().userId()).isEqualTo(Long.toString(VISITOR));
        assertThat(storedOwnerId).isEqualTo(Long.toString(VISITOR));
        assertThat(row.getUserId()).isEqualTo(VISITOR);
        verify(conversations, never()).create(eq(CONV), eq(USER), isNull());
    }

    @Test
    void employeeWithoutVisitorIdCannotContinueVisitorConversation() {
        ChatConversationVo row = new ChatConversationVo();
        row.setUserId(VISITOR);
        row.setStateVersion(0L);
        when(conversations.find(CONV)).thenReturn(row);

        assertThatThrownBy(this::load)
            .isInstanceOf(com.g2rain.common.exception.BusinessException.class)
            .extracting(ex -> ((com.g2rain.common.exception.BusinessException) ex).getErrorCode())
            .isEqualTo(com.g2rain.agent.runtime.enums.RuntimeErrorCode.CONVERSATION_FORBIDDEN.code());
    }

    @Test
    void newConversationKeepsEmployeeAsOwnerEvenWithVisitorContext() {
        when(conversations.find(CONV)).thenReturn(null);

        DefaultTurnScope turn = load(VISITOR);

        assertThat(turn.conversation().userId()).isEqualTo(Long.toString(USER));
        verify(conversations).create(eq(CONV), eq(USER), isNull());
    }

    /** 热态装载只对任务 Hash 做一次 hGetAll。 */
    @Test
    void hotLoad_taskHashOnce() {
        seedHotTask(TaskStatus.RUNNING, null, null, null, false);
        store.clearHGetAllCounts();

        load();

        assertThat(store.hGetAllCount(keys.task(TASK))).isEqualTo(1);
    }

    private DefaultTurnScope load() {
        return load(null);
    }

    private DefaultTurnScope load(Long visitorId) {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setConversationId(CONV);
        PrincipalContext context = PrincipalContext.of();
        context.setOrganId(ORGAN);
        context.setUserId(USER);
        context.setVisitorId(visitorId);
        context.setTraceId(TRACE);
        AtomicReference<DefaultTurnScope> ref = new AtomicReference<>();
        PrincipalContextHolder.runWith(context, () -> ref.set(hydrate.load(request)));
        return ref.get();
    }

    private void seedFence(@org.jspecify.annotations.Nullable String lastTraceId) {
        // Hash 字段值须是 JSON 文本（与 HashCodec / renew.lua 一致），不能写裸字符串
        store.hset(keys.state(), "userId", JSON.obj2str(JsonNodeFactory.instance.stringNode(Long.toString(USER))));
        store.hset(keys.state(), "activeTaskId", JSON.obj2str(JsonNodeFactory.instance.stringNode(TASK)));
        store.hset(keys.state(), "version", "1");
        store.hset(keys.state(), "updatedAt", Long.toString(System.currentTimeMillis()));
        if (Objects.nonNull(lastTraceId)) {
            store.hset(keys.state(), "lastTraceId", JSON.obj2str(JsonNodeFactory.instance.stringNode(lastTraceId)));
        }
    }

    private void seedHotTask(TaskStatus status, @org.jspecify.annotations.Nullable TaskCheckpoint checkpoint,
                             @org.jspecify.annotations.Nullable Prior prior,
                             @org.jspecify.annotations.Nullable List<EvidenceHead> nodeAEvidence,
                             boolean interrupted) {
        seedFence(interrupted ? "old-trace" : null);
        Map<String, List<EvidenceHead>> evidence = new LinkedHashMap<>();
        if (Objects.nonNull(nodeAEvidence)) {
            evidence.put(NODE_A, nodeAEvidence);
        }
        Map<String, String> hash = StateCodec.taskHash(metadata(status), graph(NODE_A, NODE_B), checkpoint, Map.of(),
            prior, Map.of(), evidence);
        hash.forEach((field, value) -> store.hset(keys.task(TASK), field, value));
    }

    private static TaskMetadata metadata(TaskStatus status) {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId(TASK);
        meta.setConversationId(CONV);
        meta.setStatus(status);
        return meta;
    }

    private static TaskGraph graph(String... nodeIds) {
        TaskGraph graph = new TaskGraph();
        List<TaskNode> nodes = new ArrayList<>();
        for (int i = 0, j = nodeIds.length; i < j; i++) {
            nodes.add(node(nodeIds[i], NodeStatus.READY));
        }
        graph.setNodes(nodes);
        return graph;
    }

    private static TaskNode node(String nodeId, NodeStatus status) {
        TaskNode node = new TaskNode();
        node.setNodeId(nodeId);
        node.setStatus(status);
        return node;
    }

    private static EvidenceHead startedEvidence(String id, int round) {
        return new EvidenceHead(id, "tool.write", SideEffect.WRITE, EvidenceStatus.STARTED, null, null, null,
            FailureKind.NONE, "idem-1", "hash", null, null, null, List.of(), null, round, "old-trace", null);
    }

    private static Sourced<?> sourced(String value) {
        return new Sourced<>(value, new Source(SourceType.USER, "m1", ""), false);
    }

    private static DialogueMessage message(String id, String text) {
        DialogueMessage message = new DialogueMessage(DialogueRole.USER, text);
        message.setMessageId(id);
        message.setType(MessageType.USER_TEXT);
        return message;
    }

    private static TaskRecord recordOf(String taskId) {
        return new TaskRecord(taskId, 1L, "goal", TaskStatus.SUCCEEDED, "done", null, null, null, List.of(), List.of(),
            1L);
    }

    /**
     * 冷态：一次 findInstance，元数据 / 共享 / 前情都从该行取。
     *
     * @param meta   元数据；可空表示无行
     * @param shared 任务共享
     * @param prior  前情；可空
     */
    private void stubColdTask(@org.jspecify.annotations.Nullable TaskMetadata meta,
                              Map<String, Sourced<?>> shared,
                              @org.jspecify.annotations.Nullable Prior prior) {
        TaskInstanceVo row = Objects.isNull(meta) ? null : new TaskInstanceVo();
        when(tasks.findInstance(TASK)).thenReturn(row);
        when(tasks.metadataOf(row)).thenReturn(meta);
        when(tasks.sharedOf(row)).thenReturn(shared);
        when(tasks.priorOf(row)).thenReturn(prior);
    }

    /**
     * 冷态恢复所需的图、断点与空节点空间。
     *
     * @param mysqlGraph 图
     * @param shared     任务共享
     * @param prior      前情；可空
     */
    private void stubColdRestore(TaskGraph mysqlGraph, Map<String, Sourced<?>> shared,
                                 @org.jspecify.annotations.Nullable Prior prior) {
        stubColdTask(metadata(TaskStatus.RUNNING), shared, prior);
        when(graphs.load(TASK)).thenReturn(mysqlGraph);
        when(tasks.loadCheckpoint(TASK)).thenReturn(null);
        when(graphs.loadSpace(eq(TASK), anyString())).thenReturn(null);
        when(calls.loadNodeEvidence(eq(TASK), anyString())).thenReturn(List.of());
    }
}
