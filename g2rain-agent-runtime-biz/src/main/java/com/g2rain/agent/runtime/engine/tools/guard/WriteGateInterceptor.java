package com.g2rain.agent.runtime.engine.tools.guard;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spi.Notice;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.Outcome;
import com.g2rain.agent.runtime.domain.tool.ToolCall;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.engine.state.PrewriteResult;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.ToolInterceptor;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ToolStage;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.support.ToolCallbacks;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 写工具调用前门：确认闸与预写登记。
 *
 * <p>只处理契约副作用为 WRITE 的业务工具。先查同一写操作：已有 SUCCESS 证据则复用观测，
 * 未收口证据则阻断，都不再申请确认；没有才按需确认，未确认则短路。均不会再次发起外部写副作用。已批准的写操作执行失败时，下一步改为向用户说明并询问如何处理。</p>
 *
 * @author alpha
 * @since 2026/10/4
 */
@Component
public class WriteGateInterceptor implements ToolInterceptor {

    /**
     * JSON 编解码。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 运行时状态门面：写前查重、读已有结果。
     */
    private final RuntimeStateFacade stateFacade;

    /**
     * 运行时配置：免确认的写工具名单。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 判断复用报文是否超限。
     */
    private final TokenMeter tokenMeter;

    /**
     * 创建写工具前门。
     *
     * @param stateFacade       任务记忆读写门面，用于预写登记
     * @param runtimeProperties 运行时配置，含写确认旁路工具名单
     * @param tokenMeter        判断复用报文是否超出给模型的 token 上限
     */
    public WriteGateInterceptor(RuntimeStateFacade stateFacade, RuntimeProperties runtimeProperties, TokenMeter tokenMeter) {
        this.stateFacade = stateFacade;
        this.runtimeProperties = runtimeProperties;
        this.tokenMeter = tokenMeter;
    }

    /**
     * 本拦截器所在环节：写闸，确认与预写登记。
     *
     * @return {@link ToolStage#WRITE_GATE}
     */
    @Override
    public ToolStage stage() {
        return ToolStage.WRITE_GATE;
    }

    /**
     * 先查同一写操作的已有结果，没有再按需申请确认，确认通过后预写；Proceed 把 evidenceId 写入请求供 after 结算。
     *
     * @param request 当前调用
     * @return 复用或阻断观测；允许继续时为空
     */
    @Override
    public Optional<Observation> before(ToolInvokeRequest request) {
        if (ToolCallbacks.isBuiltin(request.toolCallback())) {
            return Optional.empty();
        }

        // 只拦有契约且声明为写的调用
        ToolSpec contract = request.contract();
        if (Objects.isNull(contract) || !contract.writes()) {
            return Optional.empty();
        }

        JsonNode args = request.args();
        String idempotencyKey = IdempotencyKeyBuilder.effectiveKey(request.toolName(), contract, args);
        ToolCall call = new ToolCall(request.callId(), request.toolName(), args, idempotencyKey, SideEffect.WRITE, contract);
        // 同一写操作已成功则直接复用、仍在进行或待核实则等待，都不再申请确认
        Optional<PrewriteResult> existing = stateFacade.existing(request.context().scope(), call);
        if (existing.isPresent()) {
            return observe(request, existing.get());
        }

        boolean bypass = runtimeProperties.getState().getWriteConfirmBypassTools().contains(request.toolName());
        if ((contract.requiresConfirm() || !bypass) && !RuntimeUtils.unattended()) {
            if (!request.context().approvedWrite()) {
                // 已有另一个写工具在等确认：一次只申请一个，拒绝本次，先处理待批的那个；同一工具再次调用视为改参，覆盖
                PendingAction pending = request.context().scope().note(NodeNote.GATED_WRITE);
                if (Objects.nonNull(pending) && !pending.toolName().equals(request.toolName())) {
                    return Optional.of(Observation.rejected(
                        RuntimeErrorCode.GATED_WRITE_PENDING,
                        ModelHint.WRITE_GATED_PENDING.text("tool", pending.toolName()),
                        ModelHint.NEXT_APPROVAL.text()
                    ));
                }

                // 记下被拦下的调用（含 callId）：审批只认这一次，改参覆盖时 callId 随之更新
                request.context().scope().note(NodeNote.GATED_WRITE,
                    new PendingAction(request.callId(), request.toolName(), args, noticeTexts(request)));
                // 写调用本身正当，须先由模型申请确认：推迟，并在提示里给出下一步
                return Optional.of(Observation.deferred(
                    RuntimeErrorCode.APPROVAL_REQUIRED,
                    ModelHint.WRITE_NEED_APPROVAL.text(),
                    ModelHint.NEXT_APPROVAL.text()
                ));
            }
        }

        return observe(request, stateFacade.prewrite(request.context().scope(), call));
    }

    /**
     * 附加检查给出的警告说明，随确认内容展示给用户。
     *
     * @param request 本次请求
     * @return 警告说明；没有为空列表
     */
    private static List<String> noticeTexts(ToolInvokeRequest request) {
        return request.notices().stream().map(Notice::message).toList();
    }

    /**
     * 按预写结论放行或给出观测：Proceed 才放行；Reused / Blocked 都带观测返回，工具不会被调用。
     *
     * @param request 当前调用
     * @param result  预写结论
     * @return 复用或阻断观测；允许继续时为空
     */
    private Optional<Observation> observe(ToolInvokeRequest request, PrewriteResult result) {
        return switch (result) {
            case PrewriteResult.Proceed proceed -> {
                request.evidenceId(proceed.evidenceId());
                yield Optional.empty();
            }
            case PrewriteResult.Reused reused -> Optional.of(reusedObservation(request, reused.evidenceId()));
            case PrewriteResult.Blocked blocked -> Optional.of(blockedObservation(blocked.status()));
        };
    }

    /**
     * 已批准的写操作执行失败时，把下一步换成"向用户说明并询问如何处理"。
     *
     * <p>批准只针对那一次调用；失败后的补救是否继续、如何继续由用户决定，模型不得自行改用其它写操作。
     * 其它观测原样返回。例：确认后保存文章返回业务失败，模型收到的下一步是追问用户，而不是修正参数重试。</p>
     *
     * @param request 本次工具调用请求
     * @param result  内层拦截器处理后的观测
     * @return 原观测，或替换下一步后的观测
     */
    @Override
    public Observation after(ToolInvokeRequest request, Observation result) {
        if (result.outcome() != Outcome.FAILED || !request.context().approvedWrite()) {
            return result;
        }

        return result.withNext(ModelHint.NEXT_APPROVED_FAILED.text());
    }

    /**
     * 写闸阻断时的推迟观测：上一次同一写操作待核实或仍在进行，须等其结果。
     *
     * @param status 预写阻断状态
     * @return 待核验或进行中推迟观测
     */
    private static Observation blockedObservation(EvidenceStatus status) {
        if (status == EvidenceStatus.UNKNOWN || status == EvidenceStatus.UNKNOWN_PRE_CALL) {
            RuntimeErrorCode code = RuntimeErrorCode.WRITE_PENDING_VERIFY;
            return Observation.deferred(code, code.getMessage(), ModelHint.NEXT_WAIT_WRITE.text());
        }

        RuntimeErrorCode code = RuntimeErrorCode.WRITE_IN_FLIGHT;
        return Observation.deferred(code, code.getMessage(), ModelHint.NEXT_WAIT_WRITE.text());
    }

    /**
     * 复用已有写证据时的成功观测。
     *
     * @param request    当前工具请求
     * @param evidenceId 复用的证据 id
     * @return 带原报文体的成功观测
     */
    private Observation reusedObservation(ToolInvokeRequest request, String evidenceId) {
        JsonNode payload = stateFacade.payload(
            request.context().getFrame().turn(), request.context().getTaskId(), evidenceId
        );
        String brief = null;
        // 有报文时按给模型的可见文本返回，不再优先用结果摘要
        if (JSON.hasValue(payload)) {
            String text = JSON.obj2str(payload);
            if (Strings.isNotBlank(text)) {
                int limit = EvidenceView.itemLimit(request.context().getFrame().turn(),
                    request.context().getFrame().model(), runtimeProperties);
                brief = EvidenceView.visible(text, payload, evidenceId, runtimeProperties.getReact(), tokenMeter, limit);
            }
        }
        if (Strings.isBlank(brief)) {
            brief = request.context().scope().evidence().stream()
                .filter(head -> Objects.equals(head.evidenceId(), evidenceId))
                .map(EvidenceHead::resultBrief)
                .filter(Strings::isNotBlank)
                .findFirst()
                .orElse(null);
        }
        if (Strings.isBlank(brief)) {
            brief = ModelHint.WRITE_REUSED.text();
        }
        return Observation.success(brief, payload);
    }
}
