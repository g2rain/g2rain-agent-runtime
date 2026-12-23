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
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.store.FlushOp;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 任务 Hash 整份写入、体积上限、收尾删除与栅栏。
 *
 * @author alpha
 * @since 2026/11/22
 */
class TurnFlushPlanTest {

    private static final String ORGAN = "10001";

    private static final String USER = "20002";

    private static final String CONV = "conv-1";

    private static final String TASK = "task-1";

    private static final String TRACE = "trace-1";

    private static final String N1 = "n1";

    private static final String N2 = "n2";

    private MemoryStateStore store;

    private RuntimeProperties properties;

    private TurnFlushPlan plan;

    @BeforeEach
    void setUp() {
        store = new MemoryStateStore();
        properties = new RuntimeProperties();
        plan = new TurnFlushPlan(store, properties);
    }

    /** 终态任务也整份写入：落库前最后一次 Redis 写入失败时，下一轮能读到已结束状态。 */
    @Test
    void apply_terminalTask_writesTaskHash() {
        DefaultTurnScope turn = turn(TaskStatus.SUCCEEDED, graph(N1));
        turn.nodeOrCreate(N1);
        seedVersion(turn);
        plan.apply(turn);

        Map<String, String> hash = store.hGetAll(SessionKeys.of(turn).task(TASK));
        assertThat(StateCodec.metadata(hash.get(StateCodec.FIELD_METADATA)).getStatus())
            .isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(hasHsetKey(store.lastFlushOps(), SessionKeys.of(turn).task(TASK))).isTrue();
    }

    /** 任务状态写入后再读入，元数据、图、断点、共享值、前情、节点空间、证据完全一致。 */
    @Test
    void apply_taskHash_roundTripEquals() {
        DefaultTurnScope turn = filledTurn();
        seedVersion(turn);
        plan.apply(turn);

        Map<String, String> hash = store.hGetAll(SessionKeys.of(turn).task(TASK));
        assertThat(StateCodec.metadata(hash.get(StateCodec.FIELD_METADATA)).getTaskId()).isEqualTo(TASK);
        assertThat(StateCodec.graph(hash.get(StateCodec.FIELD_GRAPH)).getNodes())
            .extracting(TaskNode::getNodeId)
            .containsExactly(N1, N2);
        assertThat(StateCodec.checkpoint(hash.get(StateCodec.FIELD_CHECKPOINT)).getCheckpointId()).isEqualTo("cp-1");
        assertThat(StateCodec.taskShared(hash.get(StateCodec.FIELD_SHARED)).get("k").value()).isEqualTo("v");
        assertThat(StateCodec.prior(hash.get(StateCodec.FIELD_PRIOR)).tasks()).hasSize(1);
        assertThat(StateCodec.space(hash.get(StateCodec.SPACE_PREFIX + N1)).outputs().get("out").value())
            .isEqualTo("done");
        assertThat(StateCodec.space(hash.get(StateCodec.SPACE_PREFIX + N1)).state()).containsEntry("memo", "note-1");
        assertThat(StateCodec.evidence(hash.get(StateCodec.EVIDENCE_PREFIX + N1)))
            .extracting(EvidenceHead::evidenceId)
            .containsExactly("e1", "e2");
    }

    /** 同一轮多条证据，读回后顺序不变。 */
    @Test
    void apply_multipleEvidence_keepsOccurrenceOrder() {
        DefaultTurnScope turn = turn(TaskStatus.RUNNING, graph(N1));
        DefaultNodeScope node = turn.nodeOrCreate(N1);
        node.addEvidence(head("e-late", 2));
        node.addEvidence(head("e-early", 1));
        seedVersion(turn);
        plan.apply(turn);

        List<EvidenceHead> decoded = StateCodec.evidence(
            store.hGetAll(SessionKeys.of(turn).task(TASK)).get(StateCodec.EVIDENCE_PREFIX + N1));
        assertThat(decoded).extracting(EvidenceHead::evidenceId).containsExactly("e-late", "e-early");
    }

    /** 断点、便签、共享值被清除后再写入，读回后不会残留旧值。 */
    @Test
    void apply_clearedCheckpointMemoShared_leavesNoResidue() {
        DefaultTurnScope first = filledTurn();
        seedVersion(first);
        plan.apply(first);

        DefaultTurnScope second = turn(TaskStatus.RUNNING, graph(N1, N2));
        second.nodeOrCreate(N1);
        second.nodeOrCreate(N2);
        seedVersion(second);
        plan.apply(second);

        Map<String, String> hash = store.hGetAll(SessionKeys.of(second).task(TASK));
        assertThat(hash).doesNotContainKey(StateCodec.FIELD_CHECKPOINT);
        assertThat(hash).doesNotContainKey(StateCodec.FIELD_SHARED);
        assertThat(hash).doesNotContainKey(StateCodec.FIELD_PRIOR);
        assertThat(StateCodec.space(hash.get(StateCodec.SPACE_PREFIX + N1)).state()).doesNotContainKey("memo");
        assertThat(StateCodec.checkpoint(hash.get(StateCodec.FIELD_CHECKPOINT))).isNull();
        assertThat(StateCodec.taskShared(hash.get(StateCodec.FIELD_SHARED))).isEmpty();
    }

    /** 任务状态超过 flushMaxBytes 时报错。 */
    @Test
    void apply_taskHashOverFlushMax_throws() {
        properties.getState().setFlushMaxBytes(64);
        DefaultTurnScope turn = turn(TaskStatus.RUNNING, graph(N1));
        turn.nodeOrCreate(N1);
        seedVersion(turn);

        assertThatThrownBy(() -> plan.apply(turn))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.STATE_WRITE_FAILED.code());
    }

    /** 对话或报文很大时不受 flushMaxBytes 影响。 */
    @Test
    void apply_largeDialogueAndPayload_notCountedInFlushCap() {
        properties.getState().setFlushMaxBytes(2048);
        DefaultTurnScope turn = turn(TaskStatus.RUNNING, graph(N1));
        turn.nodeOrCreate(N1);
        DialogueMessage bulky = new DialogueMessage(DialogueRole.USER, "x".repeat(8000));
        bulky.setMessageId("m-big");
        turn.append(bulky);
        turn.putPayload("big-payload", JsonNodeFactory.instance.textNode("\"".repeat(450_000)));
        seedVersion(turn);

        plan.apply(turn);

        SessionKeys keys = SessionKeys.of(turn);
        assertThat(findSet(store.lastFlushOps(), keys.payload(TASK, "big-payload"))).isNotNull();
        assertThat(store.lRange(keys.dialogue(), 0, 0)).isNotEmpty();
    }

    /** 报文写入使用任务过期时间。 */
    @Test
    void apply_payloadTtl_usesTaskTtl() {
        DefaultTurnScope turn = turn(TaskStatus.RUNNING, graph(N1));
        turn.nodeOrCreate(N1);
        turn.putPayload("p1", JsonNodeFactory.instance.objectNode().put("ok", true));
        seedVersion(turn);
        plan.apply(turn);

        SessionKeys keys = SessionKeys.of(turn);
        FlushOp payload = store.lastFlushOps().stream()
            .filter(op -> Objects.equals(op.op(), FlushOp.Op.SET)
                && Objects.equals(op.key(), keys.payload(TASK, "p1")))
            .findFirst()
            .orElseThrow();
        assertThat(payload.ttl()).isEqualTo(properties.getState().getTaskTtlRunning().toMillis());
        assertThat(store.lastFlushOps()).anyMatch(op -> Objects.equals(op.op(), FlushOp.Op.EXPIRE)
            && Objects.equals(op.key(), keys.task(TASK))
            && Objects.equals(op.ttl(), properties.getState().getTaskTtlRunning().toMillis()));
    }

    /** 挂起任务使用 taskTtlSuspended。 */
    @Test
    void apply_suspended_usesSuspendedTtl() {
        DefaultTurnScope turn = turn(TaskStatus.SUSPENDED, graph(N1));
        turn.nodeOrCreate(N1);
        seedVersion(turn);
        plan.apply(turn);

        SessionKeys keys = SessionKeys.of(turn);
        assertThat(store.lastFlushOps()).anyMatch(op -> Objects.equals(op.op(), FlushOp.Op.EXPIRE)
            && Objects.equals(op.key(), keys.task(TASK))
            && Objects.equals(op.ttl(), properties.getState().getTaskTtlSuspended().toMillis()));
    }

    /** 任务记录从 MySQL 读回后，第一次写入先 DEL 再整段写回。 */
    @Test
    void apply_recordsRewrite_deletesThenWritesAll() {
        TaskRecord older = recordOf("task-old", TaskStatus.SUCCEEDED);
        TaskRecord newer = recordOf("task-new", TaskStatus.FAILED);
        DefaultTurnScope turn = TurnScopes.create(Long.valueOf(ORGAN), Long.valueOf(USER), TRACE,
            new ConversationFence(CONV, USER, TASK, 3L, TRACE, System.currentTimeMillis()),
            List.of(), List.of(older, newer), new HashMap<>(), metadata(TaskStatus.RUNNING), graph(N1),
            null, new HashMap<>(), null, new HashMap<>(), 60);
        turn.nodeOrCreate(N1);
        turn.markRecordsRewritten();
        seedVersion(turn);
        plan.apply(turn);

        SessionKeys keys = SessionKeys.of(turn);
        List<FlushOp> ops = store.lastFlushOps();
        assertThat(ops.stream().anyMatch(op -> Objects.equals(op.op(), FlushOp.Op.DEL)
            && Objects.equals(op.key(), keys.records()))).isTrue();
        assertThat(StateCodec.records(store.lRange(keys.records(), 0, 19)))
            .extracting(TaskRecord::taskId)
            .containsExactly("task-old", "task-new");
        assertThat(turn.recordsRewrite()).isFalse();
    }

    /** 任务结束后，任务键和全部报文键都被删除，包括之前轮次产生的报文。 */
    @Test
    void finish_terminal_deletesTaskAndAllPayloads() {
        DefaultTurnScope turn = turn(TaskStatus.SUCCEEDED, graph(N1));
        DefaultNodeScope node = turn.nodeOrCreate(N1);
        node.addEvidence(head("p-old", 1));
        node.addEvidence(head("p-new", 2));
        seedVersion(turn);
        store.set(SessionKeys.of(turn).payload(TASK, "p-old"), "{\"old\":true}");
        turn.putPayload("p-new", JsonNodeFactory.instance.objectNode());
        TaskRecord record = recordOf(TASK, TaskStatus.SUCCEEDED);

        plan.finish(turn, Map.of(TASK, record));

        SessionKeys keys = SessionKeys.of(turn);
        Set<String> deleted = deletedKeys(store.lastFlushOps());
        assertThat(deleted).contains(keys.task(TASK), keys.payload(TASK, "p-old"), keys.payload(TASK, "p-new"));
        assertThat(store.hGetAll(keys.task(TASK))).isEmpty();
        assertThat(store.get(keys.payload(TASK, "p-old"))).isNull();
        assertThat(store.flushCount()).isEqualTo(1);
    }

    /** 当前任务已结束：一次 flush；删任务键与报文、追加 records、清栅栏；不再写任务 Hash。 */
    @Test
    void finish_terminalTask_singleFlushClosesTask() {
        DefaultTurnScope turn = turn(TaskStatus.SUCCEEDED, graph(N1));
        turn.nodeOrCreate(N1).addEvidence(head("p1", 1));
        seedVersion(turn);
        turn.putPayload("p1", JsonNodeFactory.instance.objectNode());
        TaskRecord record = recordOf(TASK, TaskStatus.SUCCEEDED);

        plan.finish(turn, Map.of(TASK, record));

        List<FlushOp> ops = store.lastFlushOps();
        SessionKeys keys = SessionKeys.of(turn);
        assertThat(store.flushCount()).isEqualTo(1);
        assertThat(deletedKeys(ops)).contains(keys.task(TASK), keys.payload(TASK, "p1"));
        assertThat(hasLpushTrim(ops, keys.records())).isTrue();
        assertThat(hasHdel(ops, keys.state(), "activeTaskId")).isTrue();
        assertThat(hasHdel(ops, keys.state(), "lastTraceId")).isTrue();
        assertThat(hasHsetKey(ops, keys.task(TASK))).isFalse();
    }

    /** 顶替旧任务、当前进行中：一次 flush；旧任务键 DEL；当前任务写入。 */
    @Test
    void finish_replacedOld_keepsCurrentTask() {
        DefaultTurnScope turn = turn(TaskStatus.CANCELLED, graph("old-n"));
        turn.nodeOrCreate("old-n").addEvidence(head("p-old", 1));
        TaskMetadata neu = new TaskMetadata();
        neu.setTaskId("task-new");
        neu.setConversationId(CONV);
        neu.setStatus(TaskStatus.RUNNING);
        turn.start(neu, new Prior(List.of(), Map.of()));
        turn.plan(graph(N1));
        turn.nodeOrCreate(N1);
        seedVersion(turn);
        TaskRecord oldRecord = recordOf(TASK, TaskStatus.CANCELLED);

        plan.finish(turn, Map.of(TASK, oldRecord));

        List<FlushOp> ops = store.lastFlushOps();
        SessionKeys keys = SessionKeys.of(turn);
        assertThat(store.flushCount()).isEqualTo(1);
        assertThat(deletedKeys(ops)).contains(keys.task(TASK), keys.payload(TASK, "p-old"));
        assertThat(hasLpushTrim(ops, keys.records())).isTrue();
        assertThat(hasHsetKey(ops, keys.task("task-new"))).isTrue();
        assertThat(hasHdel(ops, keys.state(), "activeTaskId")).isFalse();
        assertThat(hasHdel(ops, keys.state(), "lastTraceId")).isTrue();
    }

    /** 无结束任务：一次 flush；清 lastTraceId；不追加 records。 */
    @Test
    void finish_noClosed_clearsLastTraceOnly() {
        DefaultTurnScope turn = turn(TaskStatus.RUNNING, graph(N1));
        turn.nodeOrCreate(N1);
        seedVersion(turn);

        plan.finish(turn, Map.of());

        List<FlushOp> ops = store.lastFlushOps();
        SessionKeys keys = SessionKeys.of(turn);
        assertThat(store.flushCount()).isEqualTo(1);
        assertThat(hasLpushTrim(ops, keys.records())).isFalse();
        assertThat(hasHdel(ops, keys.state(), "lastTraceId")).isTrue();
        assertThat(hasHdel(ops, keys.state(), "activeTaskId")).isFalse();
    }

    /** records 缺已结束任务 → STATE_WRITE_FAILED，不 flush。 */
    @Test
    void finish_missingRecord_throwsWithoutFlush() {
        DefaultTurnScope turn = turn(TaskStatus.SUCCEEDED, graph(N1));
        seedVersion(turn);

        assertThatThrownBy(() -> plan.finish(turn, Map.of()))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.STATE_WRITE_FAILED.code());
        assertThat(store.flushCount()).isEqualTo(0);
    }

    /** 版本栅栏不一致时写入被拒绝。 */
    @Test
    void finish_fenceMismatch_throwsFenced() {
        DefaultTurnScope turn = turn(TaskStatus.RUNNING, graph(N1));
        store.hset(SessionKeys.of(turn).state(), "version", "999");

        assertThatThrownBy(() -> plan.finish(turn, Map.of()))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.STATE_FENCED.code());
    }

    /** ops 不含报文 SET；apply 提交的列表含报文 SET。 */
    @Test
    void ops_excludesPayloadSet_applyIncludes() {
        DefaultTurnScope turn = turn(TaskStatus.RUNNING, graph(N1));
        turn.nodeOrCreate(N1);
        seedVersion(turn);
        String evidenceId = "p-inline";
        turn.putPayload(evidenceId, JsonNodeFactory.instance.objectNode().put("ok", true));
        SessionKeys keys = SessionKeys.of(turn);
        String payloadKey = keys.payload(TASK, evidenceId);

        assertThat(findSet(plan.ops(turn, keys), payloadKey)).isNull();

        plan.apply(turn);

        assertThat(findSet(store.lastFlushOps(), payloadKey)).isNotNull();
    }

    private DefaultTurnScope filledTurn() {
        TaskCheckpoint checkpoint = new TaskCheckpoint();
        checkpoint.setCheckpointId("cp-1");
        Prior prior = new Prior(List.of(recordOf("task-prev", TaskStatus.SUCCEEDED)), Map.of());
        Map<String, Sourced<?>> shared = new LinkedHashMap<>();
        shared.put("k", sourced("v"));
        DefaultTurnScope turn = TurnScopes.create(Long.valueOf(ORGAN), Long.valueOf(USER), TRACE,
            new ConversationFence(CONV, USER, TASK, 3L, TRACE, System.currentTimeMillis()),
            List.of(), List.of(), new HashMap<>(), metadata(TaskStatus.SUSPENDED), graph(N1, N2),
            checkpoint, shared, prior, new HashMap<>(), 60);
        DefaultNodeScope n1 = turn.nodeOrCreate(N1);
        n1.output("out", sourced("done"));
        n1.memo("memo", "note-1");
        n1.addEvidence(head("e1", 1));
        n1.addEvidence(head("e2", 2));
        turn.nodeOrCreate(N2);
        return turn;
    }

    private void seedVersion(DefaultTurnScope turn) {
        store.hset(SessionKeys.of(turn).state(), "version", Long.toString(turn.conversation().version()));
    }

    private static DefaultTurnScope turn(TaskStatus status, TaskGraph graph) {
        ConversationFence fence = new ConversationFence(CONV, USER, TASK, 3L, TRACE, System.currentTimeMillis());
        return TurnScopes.create(Long.valueOf(ORGAN), Long.valueOf(USER), TRACE, fence, List.of(), List.of(),
            new HashMap<>(), metadata(status), graph, null, new HashMap<>(), null, new HashMap<>(), 60);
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
            TaskNode node = new TaskNode();
            node.setNodeId(nodeIds[i]);
            node.setStatus(NodeStatus.READY);
            nodes.add(node);
        }
        graph.setNodes(nodes);
        return graph;
    }

    private static TaskRecord recordOf(String taskId, TaskStatus status) {
        return new TaskRecord(taskId, 1L, "goal", status, "done", null, null, null, List.of(), List.of(),
            System.currentTimeMillis());
    }

    private static EvidenceHead head(String id, int round) {
        return new EvidenceHead(id, "tool", SideEffect.NONE, EvidenceStatus.SUCCESS, true, false, null,
            FailureKind.NONE, null, null, "{}", "ok", null, List.of(), null, round, "trace", null);
    }

    private static Sourced<?> sourced(String value) {
        return new Sourced<>(value, new Source(SourceType.USER, "m1", ""), false);
    }

    private static Set<String> deletedKeys(List<FlushOp> ops) {
        Set<String> deleted = new HashSet<>();
        for (FlushOp op : ops) {
            if (Objects.equals(op.op(), FlushOp.Op.DEL)) {
                deleted.add(op.key());
            }
        }
        return deleted;
    }

    private static boolean hasLpushTrim(List<FlushOp> ops, String key) {
        for (FlushOp op : ops) {
            if (Objects.equals(op.op(), FlushOp.Op.LPUSH_TRIM) && Objects.equals(op.key(), key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasHdel(List<FlushOp> ops, String key, String field) {
        for (FlushOp op : ops) {
            if (Objects.equals(op.op(), FlushOp.Op.HDEL) && Objects.equals(op.key(), key)
                && Objects.equals(op.field(), field)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasHsetKey(List<FlushOp> ops, String key) {
        for (FlushOp op : ops) {
            if (Objects.equals(op.op(), FlushOp.Op.HSET) && Objects.equals(op.key(), key)) {
                return true;
            }
        }
        return false;
    }

    private static @org.jspecify.annotations.Nullable String findSet(List<FlushOp> ops, String key) {
        String value = null;
        for (int i = 0, j = ops.size(); i < j; i++) {
            FlushOp op = ops.get(i);
            if (Objects.equals(op.op(), FlushOp.Op.SET) && Objects.equals(op.key(), key)) {
                value = op.value();
            }
        }
        return value;
    }
}
