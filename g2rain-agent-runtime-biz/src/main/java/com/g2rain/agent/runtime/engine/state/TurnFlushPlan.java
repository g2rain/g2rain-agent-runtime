package com.g2rain.agent.runtime.engine.state;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.domain.state.task.ClosedTask;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.NodeSpace;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.store.FlushOp;
import com.g2rain.agent.runtime.engine.store.StateStore;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 把本轮内存视图编成 flush.lua 改动列表并提交 Redis。
 *
 * <p>轮中用 {@link #apply}；轮末 persist 成功后用 {@link #finish} 一次提交关闭任务与清空
 * {@code lastTraceId}。任务状态、实体、会话共享与模型容量每次整份写入；会话栅栏每次全量写；
 * 栅栏不符时抛业务异常。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
@Slf4j
@Component
public class TurnFlushPlan {

    /**
     * 领域对象与 flush 操作的 JSON 编解码器。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 热态 Redis。
     */
    private final StateStore store;

    /**
     * flush 体积上限与 TTL。
     */
    private final RuntimeProperties properties;

    /**
     * @param store      热态
     * @param properties 配置
     */
    public TurnFlushPlan(StateStore store, RuntimeProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    /**
     * 按本轮栅栏写入 Redis（轮中 flush，不清 {@code lastTraceId}）。
     *
     * @param turn 本轮视图
     */
    public void apply(DefaultTurnScope turn) {
        SessionKeys keys = SessionKeys.of(turn);
        submit(turn, keys, ops(turn, keys));
    }

    /**
     * 轮末收尾：已结束任务追加记录并删除任务键与报文、清空活动任务与 lastTraceId，与本轮其余改动一次提交。
     *
     * @param turn    本轮视图（persist 已成功）
     * @param records persist 写入的任务记录，taskId → 记录
     */
    public void finish(DefaultTurnScope turn, Map<String, TaskRecord> records) {
        SessionKeys keys = SessionKeys.of(turn);
        boolean terminal = turn.task().map(task -> TaskStatus.isTerminal(task.getStatus())).orElse(false);
        String terminalTaskId = terminal ? turn.task().orElseThrow().getTaskId() : null;
        List<String> terminalPayloadIds = terminal ? turn.evidencePayloadIds() : List.of();
        if (terminal) {
            // 终态任务不再整份写回，随后删除任务键
            turn.clearActiveTask();
        }
        turn.clearLastTrace();
        // 先组装本轮状态（含任务记录整段回写），再追加关闭任务的记录，避免 DEL 冲掉刚写入的新记录
        List<FlushOp> state = new ArrayList<>(ops(turn, keys));
        for (ClosedTask closed : turn.closedTasks()) {
            appendCloseOps(state, keys, closed.metadata().getTaskId(), closed.payloadIds(), records);
        }
        if (terminal) {
            appendCloseOps(state, keys, terminalTaskId, terminalPayloadIds, records);
        }
        submit(turn, keys, state);
    }

    /**
     * 校验任务 Hash 体积后，拼上报文 ops，一次提交 Redis。
     *
     * @param turn  本轮视图
     * @param keys  会话 Redis key
     * @param state 状态改动；不含报文
     */
    private void submit(DefaultTurnScope turn, SessionKeys keys, List<FlushOp> state) {
        List<FlushOp> payloads = payloadOps(turn, keys);
        // 状态部分只序列化一次：发送与报文拼接共用
        byte[] stateBytes = JSON.obj2byte(state);
        List<FlushOp> all = new ArrayList<>(state.size() + payloads.size());
        all.addAll(state);
        all.addAll(payloads);
        byte[] encoded = payloads.isEmpty() ? stateBytes : concatJsonArrays(stateBytes, JSON.obj2byte(payloads));
        boolean ok;
        try {
            ok = store.flush(keys.state(), turn.conversation().version(), all, encoded);
        } catch (RuntimeException e) {
            log.error("failed to submit", e);
            throw new BusinessException(RuntimeErrorCode.STATE_UNAVAILABLE);
        }
        if (!ok) {
            // Lua 返回 0：本轮 version 已不是 Redis 栅栏，内存改动不得当权威
            throw new BusinessException(RuntimeErrorCode.STATE_FENCED);
        }
        turn.markDialogueFlushed();
        turn.markRecordsFlushed();
        turn.markPayloadsFlushed();
        StateSizeProbe.record(all);
    }

    /**
     * 拼接两个 JSON 数组字节，供状态 ops 与报文 ops 一次发给 Lua。
     *
     * @param left  左侧数组（状态）
     * @param right 右侧数组（报文）
     * @return 合并后的数组 JSON
     */
    private static byte[] concatJsonArrays(byte[] left, byte[] right) {
        // "[]" 空数组直接取另一侧；否则去掉左尾 ] 与右首 [，中间补逗号
        if (left.length <= 2) {
            return right;
        }
        if (right.length <= 2) {
            return left;
        }
        byte[] out = new byte[left.length + right.length - 1];
        System.arraycopy(left, 0, out, 0, left.length - 1);
        out[left.length - 1] = (byte) ',';
        System.arraycopy(right, 1, out, left.length, right.length - 1);
        return out;
    }

    /**
     * 已结束任务：追加记录、删任务键与全部报文。
     *
     * @param ops        关闭改动
     * @param keys       会话 Redis key
     * @param taskId     任务 id
     * @param payloadIds 待删报文 id
     * @param records    persist 写入的任务记录
     */
    private void appendCloseOps(List<FlushOp> ops, SessionKeys keys, String taskId, List<String> payloadIds,
                                Map<String, TaskRecord> records) {
        TaskRecord record = records.get(taskId);
        if (Objects.isNull(record)) {
            throw new BusinessException(RuntimeErrorCode.STATE_WRITE_FAILED);
        }
        ops.add(FlushOp.lpushTrim(keys.records(), StateCodec.record(record), properties.getState().getRecordsMax()));
        ops.add(FlushOp.del(keys.task(taskId)));
        for (String payloadId : payloadIds) {
            ops.add(FlushOp.del(keys.payload(taskId, payloadId)));
        }
    }

    /**
     * 把本轮栅栏、待刷交互历史、实体、会话共享与任务 Hash 编成 Lua 改动列表。
     *
     * @param turn 本轮视图
     * @param keys 会话 Redis key
     * @return 本轮 flush 操作
     */
    public List<FlushOp> ops(DefaultTurnScope turn, SessionKeys keys) {
        List<FlushOp> ops = new ArrayList<>();
        // 栅栏：renew.lua 也会写 state，每次全量 HSET + null 字段 HDEL；摘要随栅栏写入
        writeFence(ops, keys, turn.conversation(), turn.summary().orElse(null));
        long dialogueMax = properties.getState().getDialogueMax();
        // 附件描述写回或从 MySQL 读回：先删列表再整段推入，避免同一条出现两份
        if (turn.dialogueRewrite()) {
            ops.add(FlushOp.del(keys.dialogue()));
        }
        turn.pendingDialogue().forEach(message ->
            ops.add(FlushOp.lpushTrim(keys.dialogue(), StateCodec.message(message), dialogueMax)));
        // 任务记录从 MySQL 读回：先删再按时间正序整段推入
        if (turn.recordsRewrite()) {
            ops.add(FlushOp.del(keys.records()));
            long recordsMax = properties.getState().getRecordsMax();
            turn.records().forEach(record ->
                ops.add(FlushOp.lpushTrim(keys.records(), StateCodec.record(record), recordsMax)));
        }
        replaceHash(ops, keys.entities(), StateCodec.entitiesHash(turn.entities()));
        replaceHash(ops, keys.sessionShared(), StateCodec.sharedHash(turn.sessionShared()));
        replaceHash(ops, keys.modelCapacities(),
            StateCodec.modelCapacitiesHash(turn.modelCapacities(), turn.defaultSelectedModel()));
        // 有当前任务就整份写入（含终态）：落库前最后一次 Redis 写入若跳过终态，会留下「运行中」旧状态
        turn.task().ifPresent(task -> writeTask(ops, keys, turn, task));
        // 会话级 key 随会话过期；每轮写后设置，只有一轮的会话也不会常驻
        long conversationTtlMs = properties.getState().getConversationTtl().toMillis();
        ops.add(FlushOp.expire(keys.dialogue(), conversationTtlMs));
        ops.add(FlushOp.expire(keys.records(), conversationTtlMs));
        ops.add(FlushOp.expire(keys.entities(), conversationTtlMs));
        ops.add(FlushOp.expire(keys.sessionShared(), conversationTtlMs));
        ops.add(FlushOp.expire(keys.modelCapacities(), conversationTtlMs));
        return ops;
    }

    /**
     * 会话 Hash 整份覆盖：先删再写入全部字段，空 Hash 也能清掉旧字段。
     *
     * @param ops  改动
     * @param key  Redis key
     * @param hash 本次全量字段
     */
    private static void replaceHash(List<FlushOp> ops, String key, Map<String, String> hash) {
        ops.add(FlushOp.del(key));
        hash.forEach((field, value) -> ops.add(FlushOp.hset(key, field, value, null)));
    }

    /**
     * 会话栅栏每次全量写：非空字段 HSET，null 字段 HDEL；有摘要时一并写入；不登记 ledger。
     *
     * @param ops     改动
     * @param keys    会话 key
     * @param fence   栅栏
     * @param summary 会话摘要；可空
     */
    private static void writeFence(List<FlushOp> ops, SessionKeys keys, ConversationFence fence,
                                   @Nullable DialogueSummary summary) {
        String key = keys.state();
        StateCodec.fenceHash(fence).forEach((field, value) -> ops.add(FlushOp.hset(key, field, value, null)));
        for (String field : StateCodec.fenceCleared(fence)) {
            ops.add(FlushOp.hdel(key, field));
        }
        // 回灌或本轮持有的摘要走 flush.lua，与栅栏同一次提交
        if (Objects.nonNull(summary)) {
            summary.toHash().forEach((field, value) -> ops.add(FlushOp.hset(key, field, value, null)));
        }
    }

    /**
     * 任务 Hash 整份写入：先删再逐字段 HSET，最后设置过期时间。
     *
     * @param ops  改动
     * @param keys key
     * @param turn 本轮
     * @param task 任务
     */
    private void writeTask(List<FlushOp> ops, SessionKeys keys, DefaultTurnScope turn, TaskMetadata task) {
        String taskId = task.getTaskId();
        Map<String, NodeSpace> spaces = new LinkedHashMap<>();
        Map<String, List<EvidenceHead>> evidence = new LinkedHashMap<>();
        // 图中节点即使本轮未改也整份写入；未挂上的节点按空空间、空证据处理
        for (TaskNode graphNode : turn.graph().getNodes()) {
            String nodeId = graphNode.getNodeId();
            DefaultNodeScope node = turn.node(nodeId).orElse(null);
            if (Objects.isNull(node)) {
                continue;
            }
            spaces.put(nodeId, node.space());
            evidence.put(nodeId, node.evidence());
        }
        Map<String, String> hash = StateCodec.taskHash(task, turn.graph(), turn.checkpoint().orElse(null),
            turn.shared(), turn.prior().orElse(null), spaces, evidence);
        if (taskHashBytes(hash) > properties.getState().getFlushMaxBytes()) {
            throw new BusinessException(RuntimeErrorCode.STATE_WRITE_FAILED);
        }
        String key = keys.task(taskId);
        long ttlMs = taskTtl(task).toMillis();
        ops.add(FlushOp.del(key));
        hash.forEach((field, value) -> ops.add(FlushOp.hset(key, field, value, null)));
        ops.add(FlushOp.expire(key, ttlMs));
    }

    /**
     * 任务 Hash 字段名与值的 UTF-8 字节合计。
     *
     * @param hash 任务 Hash
     * @return 字节数
     */
    private static long taskHashBytes(Map<String, String> hash) {
        long bytes = 0L;
        for (Map.Entry<String, String> entry : hash.entrySet()) {
            bytes += entry.getKey().getBytes(StandardCharsets.UTF_8).length;
            bytes += entry.getValue().getBytes(StandardCharsets.UTF_8).length;
        }
        return bytes;
    }

    /**
     * 按任务粗状态选取过期时间：挂起用 {@code taskTtlSuspended}，其余用 {@code taskTtlRunning}。
     *
     * @param task 任务元数据；可空则按运行中
     * @return 过期时长
     */
    private Duration taskTtl(@Nullable TaskMetadata task) {
        if (Objects.nonNull(task) && Objects.equals(task.getStatus(), TaskStatus.SUSPENDED)) {
            return properties.getState().getTaskTtlSuspended();
        }
        return properties.getState().getTaskTtlRunning();
    }

    /**
     * 本轮待写报文的 Redis 改动；不计入 flush-max-bytes。报文一律使用任务过期时间。
     *
     * @param turn 本轮视图
     * @param keys 会话 Redis key
     * @return 报文 SET；无活动任务时为空列表
     */
    private List<FlushOp> payloadOps(DefaultTurnScope turn, SessionKeys keys) {
        return turn.task().map(task -> {
            List<FlushOp> ops = new ArrayList<>();
            String taskId = task.getTaskId();
            long ttlMs = taskTtl(task).toMillis();
            turn.payloads().forEach((id, payload) -> {
                // payload 为 null 时写成 JSON null 文本，避免 FlushOp 收到空引用
                String body = Objects.requireNonNullElse(JSON.obj2str(payload), "null");
                ops.add(FlushOp.set(keys.payload(taskId, id), body, ttlMs));
            });
            return ops;
        }).orElseGet(List::of);
    }
}
