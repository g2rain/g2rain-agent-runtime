package com.g2rain.agent.runtime.engine.state.repo;

import com.g2rain.agent.runtime.converter.ToolCallRecordConverter;
import com.g2rain.agent.runtime.domain.state.task.EntitySeed;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.dto.ToolCallRecordDto;
import com.g2rain.agent.runtime.dto.ToolCallRecordSelectDto;
import com.g2rain.agent.runtime.service.ToolCallRecordService;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.vo.ToolCallRecordVo;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 工具调用仓储：{@code tool_call_record} 的读写，证据头的冷存储。
 *
 * @author alpha
 * @since 2026/10/12
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CallRepository {

    /**
     * 工具调用结果摘要与错误信息的长度上限（列宽 1000）。
     */
    private static final int CALL_SUMMARY_MAX = 1000;

    /**
     * 错误码列宽上限。
     */
    private static final int ERROR_CODE_MAX = 64;

    /**
     * 实体候选与库列文本互转。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 实体候选列表的反序列化类型。
     */
    private static final TypeReference<List<EntitySeed>> ENTITY_SEEDS = new TypeReference<>() {

    };

    /**
     * 工具调用记录表服务。
     */
    private final ToolCallRecordService toolCallRecordService;

    /**
     * 按 callId 查工具调用行。
     *
     * @param callId 证据 / 调用 id
     * @return 行；没有为 {@code null}
     */
    public @Nullable ToolCallRecordVo find(String callId) {
        ToolCallRecordSelectDto query = new ToolCallRecordSelectDto();
        query.setCallId(callId);
        List<ToolCallRecordVo> list = toolCallRecordService.selectList(query);
        return Collections.isEmpty(list) ? null : list.getFirst();
    }

    /**
     * 调用记录上保存的响应报文。
     *
     * @param callId 调用 id
     * @return 响应 JSON；没有为 {@code null}
     */
    public @Nullable String response(String callId) {
        ToolCallRecordVo row = find(callId);
        return Objects.isNull(row) || Strings.isBlank(row.getResponse()) ? null : row.getResponse();
    }

    /**
     * 按调用 id 批量取完整入参（只查 call_id、request 两列）。
     *
     * @param taskId  任务 id
     * @param callIds 调用 / 证据 id
     * @return callId → request JSON 文本；没有的 id 不在结果中
     */
    public Map<String, String> requests(String taskId, Collection<String> callIds) {
        if (Strings.isBlank(taskId) || Collections.isEmpty(callIds)) {
            return Map.of();
        }
        try {
            Map<String, String> result = new LinkedHashMap<>();
            for (ToolCallRecordVo row : toolCallRecordService.selectRequests(taskId, callIds)) {
                if (Strings.isNotBlank(row.getCallId()) && Strings.isNotBlank(row.getRequest())) {
                    result.put(row.getCallId(), row.getRequest());
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("[CallRepository] requests failed taskId={}", taskId, e);
            throw RepoSupport.unavailable(e);
        }
    }

    /**
     * Redis 证据 Hash 为空时，从 {@code tool_call_record} 回灌本节点摘要。
     *
     * @param taskId 任务 id
     * @param nodeId 节点 id
     * @return 证据头列表，按发生顺序（旧的在前）；参数空或没有行为空列表
     */
    public List<EvidenceHead> loadNodeEvidence(String taskId, String nodeId) {
        if (Strings.isBlank(taskId) || Strings.isBlank(nodeId)) {
            return List.of();
        }
        try {
            ToolCallRecordSelectDto query = new ToolCallRecordSelectDto();
            query.setTaskId(taskId);
            query.setNodeId(nodeId);
            List<ToolCallRecordVo> list = toolCallRecordService.selectList(query);
            if (Collections.isEmpty(list)) {
                return List.of();
            }
            List<EvidenceHead> heads = new ArrayList<>(list.size());
            // 查询按 id 倒序返回，倒着遍历还原发生顺序
            for (int i = list.size() - 1; i >= 0; i--) {
                EvidenceHead head = toHead(list.get(i));
                if (Objects.nonNull(head)) {
                    heads.add(head);
                }
            }
            return heads;
        } catch (Exception e) {
            log.warn("[CallRepository] loadNodeEvidence failed taskId={} nodeId={}", taskId, nodeId, e);
            throw RepoSupport.unavailable(e);
        }
    }

    /**
     * Redis writes 索引未命中时，按任务 + 工具 + 幂等键查有效写证据。
     *
     * @param taskId   任务 id
     * @param toolName 工具名
     * @param key      幂等键
     * @return 仍占用幂等槽的写证据；没有为空 Optional
     */
    public Optional<EvidenceHead> findLiveWrite(String taskId, String toolName, String key) {
        if (Strings.isBlank(taskId) || Strings.isBlank(toolName) || Strings.isBlank(key)) {
            return Optional.empty();
        }
        try {
            ToolCallRecordSelectDto query = new ToolCallRecordSelectDto();
            query.setTaskId(taskId);
            query.setToolName(toolName);
            query.setIdempotencyKey(key);
            List<ToolCallRecordVo> list = toolCallRecordService.selectList(query);
            if (Collections.isEmpty(list)) {
                return Optional.empty();
            }
            for (ToolCallRecordVo vo : list) {
                EvidenceHead head = toHead(vo);
                if (Objects.nonNull(head) && head.status().holdsSlot(head.businessOk())) {
                    return Optional.of(head);
                }
            }
            return Optional.empty();
        } catch (Exception e) {
            log.warn("[CallRepository] findLiveWrite failed taskId={} tool={}", taskId, toolName, e);
            throw RepoSupport.unavailable(e);
        }
    }

    /**
     * 插入一条工具调用记录；错误信息按列宽截断，失败直接向上抛出。
     *
     * @param dto 已填必填字段的调用行
     */
    public void insert(ToolCallRecordDto dto) {
        dto.setErrorMessage(RuntimeUtils.clip(dto.getErrorMessage(), CALL_SUMMARY_MAX));
        toolCallRecordService.save(dto);
    }

    /**
     * 更新调用状态与可选响应。
     *
     * @param callId    调用 id
     * @param status    新状态
     * @param response  响应 JSON；可空
     * @param summary   结果摘要；可空
     * @param errorCode 错误码；可空
     */
    public void update(String callId, String status, @Nullable String response, @Nullable String summary, @Nullable String errorCode) {
        ToolCallRecordVo existing = find(callId);
        if (Objects.isNull(existing)) {
            return;
        }
        ToolCallRecordDto dto = ToolCallRecordConverter.INSTANCE.vo2dto(existing);
        dto.setCallStatus(status);
        dto.setResponse(response);
        dto.setResultSummary(RuntimeUtils.clip(summary, CALL_SUMMARY_MAX));
        dto.setErrorCode(RuntimeUtils.clip(errorCode, ERROR_CODE_MAX));
        toolCallRecordService.save(dto);
    }

    /**
     * 按证据摘要更新调用行（含业务语义字段）。
     *
     * @param head     证据头（状态、摘要、业务成败等）
     * @param response 响应 JSON；可空
     */
    public void update(EvidenceHead head, @Nullable String response) {
        update(head, response, null);
    }

    /**
     * 按证据摘要更新调用行，并写入工具实际执行的耗时。
     *
     * @param head       证据头（状态、摘要、业务成败等）
     * @param response   响应 JSON；可空
     * @param durationMs 耗时毫秒；为空时保留原值
     */
    public void update(EvidenceHead head, @Nullable String response, @Nullable Long durationMs) {
        ToolCallRecordVo existing = find(head.evidenceId());
        if (Objects.isNull(existing)) {
            return;
        }

        toolCallRecordService.save(merge(existing, head, response, durationMs));
    }

    /**
     * 轮末把证据头状态追到调用记录：一次查出本任务的调用行，只写有变化的；没有记录的证据跳过。
     *
     * @param taskId 任务 id
     * @param heads  证据头
     */
    public void syncHeads(String taskId, Collection<EvidenceHead> heads) {
        if (heads.isEmpty()) {
            return;
        }

        ToolCallRecordSelectDto query = new ToolCallRecordSelectDto();
        query.setTaskId(taskId);
        Map<String, ToolCallRecordVo> byCallId = toolCallRecordService.selectList(query).stream()
            .collect(Collectors.toMap(ToolCallRecordVo::getCallId, vo -> vo, (a, _) -> a));
        heads.forEach(head -> {
            ToolCallRecordVo existing = byCallId.get(head.evidenceId());
            if (Objects.isNull(existing)) {
                return;
            }

            ToolCallRecordDto merged = merge(existing, head, existing.getResponse(), null);
            if (!merged.equals(ToolCallRecordConverter.INSTANCE.vo2dto(existing))) {
                toolCallRecordService.save(merged);
            }
        });
    }

    /**
     * 把证据头上的调用态与业务语义写到调用行。
     *
     * @param dto  待写入的调用行
     * @param head 证据头
     */
    public void fill(ToolCallRecordDto dto, EvidenceHead head) {
        dto.setCallId(head.evidenceId());
        dto.setCallStatus(head.status().name());
        dto.setRound(head.round());
        dto.setArgsHash(head.argsHash());
        dto.setIdempotencyKey(head.idempotencyKey());
        dto.setResultSummary(RuntimeUtils.clip(head.resultBrief(), CALL_SUMMARY_MAX));
        dto.setErrorCode(RuntimeUtils.clip(head.errorCode(), ERROR_CODE_MAX));
        dto.setErrorMessage(RuntimeUtils.clip(head.detail(), CALL_SUMMARY_MAX));
        if (Objects.nonNull(head.businessOk())) {
            dto.setBusinessOk(head.businessOk() ? (byte) 1 : (byte) 0);
        }
        dto.setEmptyResult(Boolean.TRUE.equals(head.empty()) ? (byte) 1 : (byte) 0);
        dto.setFailureKind(head.failureKind().name());
        dto.setEntities(entitiesText(head.entities()));
        dto.setPayloadId(head.payloadId());
    }

    /**
     * 在已有调用行上叠加证据头的状态与业务语义字段。
     *
     * @param existing   已有调用行
     * @param head       证据头
     * @param response   响应 JSON；可空
     * @param durationMs 耗时毫秒；为空时保留原值
     * @return 待保存的调用行
     */
    private ToolCallRecordDto merge(ToolCallRecordVo existing, EvidenceHead head, @Nullable String response,
                                    @Nullable Long durationMs) {
        ToolCallRecordDto dto = ToolCallRecordConverter.INSTANCE.vo2dto(existing);
        fill(dto, head);
        dto.setResponse(response);
        if (Objects.nonNull(durationMs)) {
            dto.setDurationMs(durationMs);
        }
        return dto;
    }

    /**
     * 调用记录行转证据头。
     *
     * @param vo 表行
     * @return 证据头；缺 callId 为 {@code null}
     * @throws IllegalArgumentException 状态、副作用或失败类别不是已知枚举值时抛出
     */
    private @Nullable EvidenceHead toHead(ToolCallRecordVo vo) {
        if (Strings.isBlank(vo.getCallId())) {
            return null;
        }

        // 空值按正常缺省；不认识的值直接抛出（调用方转为状态不可用），不静默降级：写记录读成「无副作用」会脱离写保护
        EvidenceStatus status = Strings.isBlank(vo.getCallStatus())
            ? EvidenceStatus.STARTED : EvidenceStatus.valueOf(vo.getCallStatus());
        SideEffect sideEffect = Strings.isBlank(vo.getSideEffect())
            ? SideEffect.NONE : SideEffect.valueOf(vo.getSideEffect());
        FailureKind kind = Strings.isBlank(vo.getFailureKind())
            ? FailureKind.NONE : FailureKind.valueOf(vo.getFailureKind());
        int round = Objects.isNull(vo.getRound()) ? 0 : vo.getRound();
        return EvidenceHead.fromRecord(vo.getCallId(), vo.getToolName(), sideEffect, status, flag(vo.getBusinessOk()),
            flag(vo.getEmptyResult()), kind, vo.getIdempotencyKey(), vo.getArgsHash(), vo.getResultSummary(),
            vo.getErrorCode(), entitySeeds(vo.getEntities()), vo.getPayloadId(), round,
            Objects.toString(vo.getTraceId(), ""), vo.getErrorMessage());
    }

    /**
     * 实体候选写成库列文本。
     *
     * @param entities 实体候选
     * @return JSON 文本；没有候选时为 {@code null}
     */
    private static @Nullable String entitiesText(List<EntitySeed> entities) {
        return entities.isEmpty() ? null : JSON.obj2str(entities);
    }

    /**
     * 库列文本转实体候选。
     *
     * @param json 实体 JSON；可空
     * @return 实体候选；空白或解析不到时为空列表
     */
    private static List<EntitySeed> entitySeeds(@Nullable String json) {
        if (Strings.isBlank(json)) {
            return List.of();
        }

        return Objects.requireNonNullElse(JSON.str2obj(json, ENTITY_SEEDS), List.of());
    }

    /**
     * 字节标志转布尔。
     *
     * @param value 库字段；可空
     * @return {@code null} 保持空；非 0 为 {@code true}
     */
    private static @Nullable Boolean flag(@Nullable Byte value) {
        if (Objects.isNull(value)) {
            return null;
        }
        return value != 0;
    }
}
