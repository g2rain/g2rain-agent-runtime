package com.g2rain.agent.runtime.domain.state.task;

import com.g2rain.agent.runtime.domain.tool.ToolResult;
import com.g2rain.agent.runtime.spec.SideEffect;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 节点证据的轻量索引和摘要。
 *
 * <p>对象保留调用结果判定、幂等键、抽取统计和定位信息；较大的原始报文通过
 * {@code payloadId} 单独存取。这样热状态可以快速完成完成条件判断，同时仍能按
 * {@code evidenceId} 回查完整证据。</p>
 *
 * @param evidenceId     证据 id，同时是 tool_call_record.call_id
 * @param toolName       工具名
 * @param sideEffect     NONE / WRITE
 * @param status         调用态
 * @param businessOk     业务是否成功；无法判断为空
 * @param empty          结构空或 extracts 全 0
 * @param extractCounts  各 extracts.key 的条数
 * @param failureKind    失败分类；成功为 NONE
 * @param idempotencyKey 写工具业务幂等键
 * @param argsHash       业务入参摘要
 * @param argsBrief      参数摘要文案
 * @param resultBrief    结果摘要文案
 * @param errorCode      错误码
 * @param entities       抽出的实体候选；没有为空列表
 * @param payloadId      超大报文落库行 id
 * @param round          所在 ReAct 轮次
 * @param traceId        本轮 traceId
 * @param detail         未成功（执行失败或业务失败）时返回给模型的完整说明"原因。下一步：…"；成功为 {@code null}
 * @author alpha
 * @since 2026/10/3
 */
public record EvidenceHead(String evidenceId, String toolName, SideEffect sideEffect, EvidenceStatus status,
                           @Nullable Boolean businessOk, @Nullable Boolean empty,
                           @Nullable Map<String, Integer> extractCounts, FailureKind failureKind,
                           @Nullable String idempotencyKey, @Nullable String argsHash, @Nullable String argsBrief,
                           @Nullable String resultBrief, @Nullable String errorCode, List<EntitySeed> entities,
                           @Nullable String payloadId, int round, String traceId, @Nullable String detail) {

    /**
     * 实体候选复制为不可变列表；传入为空时记成空列表。
     */
    public EvidenceHead {
        // 没传候选时记成空列表，避免调用方和反序列化传入 null
        entities = List.copyOf(entities);
    }

    /**
     * 是否算调用完成：调用成功且业务未判失败；空结果也算完成。
     *
     * @return 完成时为 {@code true}
     */
    public boolean done() {
        return status.done(businessOk);
    }

    /**
     * 工具调用前登记：状态 {@link EvidenceStatus#STARTED}，尚无结果字段。
     *
     * @param evidenceId     证据 id（与 callId 相同）
     * @param toolName       工具名
     * @param sideEffect     副作用
     * @param idempotencyKey 写工具幂等键；可空
     * @param argsHash       入参摘要哈希；可空
     * @param argsBrief      入参摘要文案；可空
     * @param round          所在 ReAct 轮次
     * @param traceId        本轮 traceId
     * @return 新证据头
     */
    public static EvidenceHead started(String evidenceId, String toolName, SideEffect sideEffect,
                                       @Nullable String idempotencyKey, @Nullable String argsHash,
                                       @Nullable String argsBrief, int round, String traceId) {
        return new EvidenceHead(evidenceId, toolName, sideEffect, EvidenceStatus.STARTED, null, null, null,
            FailureKind.NONE, idempotencyKey, argsHash, argsBrief, null, null, List.of(), null, round, traceId, null);
    }

    /**
     * 从写索引拼出的轻量头：仅身份、状态与幂等键，结果字段为空。
     *
     * @param evidenceId     证据 id
     * @param toolName       工具名
     * @param status         调用态
     * @param businessOk     业务是否成功；可空
     * @param idempotencyKey 幂等键；可空
     * @return 新证据头
     */
    public static EvidenceHead indexed(String evidenceId, String toolName, EvidenceStatus status,
                                       @Nullable Boolean businessOk, @Nullable String idempotencyKey) {
        return new EvidenceHead(evidenceId, toolName, SideEffect.WRITE, status, businessOk, null, null,
            FailureKind.NONE, idempotencyKey, null, null, null, null, List.of(), null, 0, "", null);
    }

    /**
     * 从调用记录表行还原证据头。
     *
     * @param evidenceId     证据 id
     * @param toolName       工具名
     * @param sideEffect     副作用
     * @param status         调用态
     * @param businessOk     业务是否成功；可空
     * @param empty          是否空结果；可空
     * @param failureKind    失败分类
     * @param idempotencyKey 幂等键；可空
     * @param argsHash       入参摘要哈希；可空
     * @param resultBrief    结果摘要；可空
     * @param errorCode      错误码；可空
     * @param entities       实体候选；没有为空列表
     * @param payloadId      报文 id；可空
     * @param round          轮次
     * @param traceId        链路标识
     * @param detail         失败说明；可空
     * @return 新证据头
     */
    public static EvidenceHead fromRecord(String evidenceId, String toolName, SideEffect sideEffect,
                                          EvidenceStatus status, @Nullable Boolean businessOk,
                                          @Nullable Boolean empty, FailureKind failureKind,
                                          @Nullable String idempotencyKey, @Nullable String argsHash,
                                          @Nullable String resultBrief, @Nullable String errorCode,
                                          List<EntitySeed> entities, @Nullable String payloadId, int round,
                                          String traceId, @Nullable String detail) {
        return new EvidenceHead(evidenceId, toolName, sideEffect, status, businessOk, empty, null, failureKind,
            idempotencyKey, argsHash, null, resultBrief, errorCode, entities, payloadId, round, traceId, detail);
    }

    /**
     * 改调用态。
     *
     * @param status 新状态
     * @return 新证据头
     */
    public EvidenceHead withStatus(EvidenceStatus status) {
        return withStatus(status, failureKind, errorCode);
    }

    /**
     * 改调用态、失败分类与错误码。
     *
     * @param status    新状态
     * @param kind      失败分类
     * @param errorCode 错误码；可空
     * @return 新证据头
     */
    public EvidenceHead withStatus(EvidenceStatus status, FailureKind kind, @Nullable String errorCode) {
        return copy(evidenceId, toolName, sideEffect, status, businessOk, empty, extractCounts, kind,
            idempotencyKey, argsHash, argsBrief, resultBrief, errorCode, entities, payloadId, round, traceId, detail);
    }

    /**
     * 收口未知写证据：改调用态、业务结论与失败分类。
     *
     * @param status     新状态
     * @param businessOk 业务是否成功；可空
     * @param kind       失败分类
     * @return 新证据头
     */
    public EvidenceHead withOutcome(EvidenceStatus status, @Nullable Boolean businessOk, FailureKind kind) {
        return copy(evidenceId, toolName, sideEffect, status, businessOk, empty, extractCounts, kind,
            idempotencyKey, argsHash, argsBrief, resultBrief, errorCode, entities, payloadId, round, traceId, detail);
    }

    /**
     * 写入调用结果；身份、入参与定位信息保持不变。
     *
     * @param result      工具结果
     * @param resultBrief 已裁剪的结果摘要；可空
     * @param entities    实体候选；没有为空列表
     * @param detail      未成功时的完整说明；可空
     * @return 新证据头
     */
    public EvidenceHead withResult(ToolResult result, @Nullable String resultBrief, List<EntitySeed> entities,
                                   @Nullable String detail) {
        return copy(evidenceId, toolName, sideEffect, result.status(), result.businessOk(), result.empty(),
            result.extractCounts(), result.failureKind(), idempotencyKey, argsHash, argsBrief, resultBrief,
            result.errorCode(), entities, payloadId, round, traceId, detail);
    }

    /**
     * 改报文 id。
     *
     * @param payloadId 报文 id；可空表示内联
     * @return 新证据头
     */
    public EvidenceHead withPayloadId(@Nullable String payloadId) {
        return copy(evidenceId, toolName, sideEffect, status, businessOk, empty, extractCounts, failureKind,
            idempotencyKey, argsHash, argsBrief, resultBrief, errorCode, entities, payloadId, round, traceId, detail);
    }

    /**
     * 全参复制：仅 {@code with*} 内部使用，避免四处各写一遍构造。
     *
     * @param evidenceId     证据 id
     * @param toolName       工具名
     * @param sideEffect     副作用
     * @param status         调用态
     * @param businessOk     业务是否成功；可空
     * @param empty          是否空结果；可空
     * @param extractCounts  抽取条数；可空
     * @param failureKind    失败分类
     * @param idempotencyKey 幂等键；可空
     * @param argsHash       入参摘要哈希；可空
     * @param argsBrief      入参摘要文案；可空
     * @param resultBrief    结果摘要；可空
     * @param errorCode      错误码；可空
     * @param entities       实体候选；没有为空列表
     * @param payloadId      报文 id；可空
     * @param round          轮次
     * @param traceId        链路标识
     * @param detail         失败说明；可空
     * @return 新证据头
     */
    private EvidenceHead copy(String evidenceId, String toolName, SideEffect sideEffect, EvidenceStatus status,
                              @Nullable Boolean businessOk, @Nullable Boolean empty,
                              @Nullable Map<String, Integer> extractCounts, FailureKind failureKind,
                              @Nullable String idempotencyKey, @Nullable String argsHash, @Nullable String argsBrief,
                              @Nullable String resultBrief, @Nullable String errorCode, List<EntitySeed> entities,
                              @Nullable String payloadId, int round, String traceId, @Nullable String detail) {
        return new EvidenceHead(evidenceId, toolName, sideEffect, status, businessOk, empty, extractCounts, failureKind,
            idempotencyKey, argsHash, argsBrief, resultBrief, errorCode, entities, payloadId, round, traceId, detail);
    }
}
