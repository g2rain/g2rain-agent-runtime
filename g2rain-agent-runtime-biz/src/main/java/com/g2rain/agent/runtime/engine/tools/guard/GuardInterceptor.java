package com.g2rain.agent.runtime.engine.tools.guard;


import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.engine.tools.ToolInterceptor;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ToolStage;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.spi.AgentOwner;
import com.g2rain.agent.runtime.spi.Call;
import com.g2rain.agent.runtime.spi.CallView;
import com.g2rain.agent.runtime.spi.Denial;
import com.g2rain.agent.runtime.spi.GuardVerdict;
import com.g2rain.agent.runtime.spi.Notice;
import com.g2rain.agent.runtime.spi.ToolGuard;
import com.g2rain.agent.runtime.support.ConversationOwner;
import com.g2rain.agent.runtime.support.ToolCallbacks;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 附加检查门：依次调用全部 {@link ToolGuard}，首个拒绝即短路。
 *
 * <p>排在参数契约之后、重复调用熔断之前。没有任何实现、内置工具、无技能、
 * 或用户确认后执行的写调用时跳过。拦下发生在调用前，不登记证据、不触发审批；
 * 全部放行时收集各实现给出的警告，记到本次请求上。</p>
 *
 * <p>同时维护节点便签：拒绝记 {@link NodeNote#GUARD_DENIAL}（并清补查），补查记 {@link NodeNote#GUARD_LOOKUP}；
 * 被拦下的工具之后放行时清除对应便签。</p>
 *
 * @author alpha
 * @since 2026/11/17
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GuardInterceptor implements ToolInterceptor {

    /**
     * 调用前附加检查；没有实现时为空列表。
     */
    private final List<ToolGuard> guards;

    /**
     * 证据读取：取本节点与上游已成功的调用。
     */
    private final EvidenceReader evidenceReader;

    /**
     * 本拦截器所在环节：附加检查，依次调用全部调用前检查。
     *
     * @return {@link ToolStage#GUARD}
     */
    @Override
    public ToolStage stage() {
        return ToolStage.GUARD;
    }

    /**
     * 调用前依次做附加检查；首个拒绝或抛异常时短路为拒绝观测。
     *
     * @param request 本次工具调用请求
     * @return 被拒观测；放行时为空
     */
    @Override
    public Optional<Observation> before(ToolInvokeRequest request) {
        if (guards.isEmpty() || ToolCallbacks.isBuiltin(request.toolCallback())) {
            return Optional.empty();
        }

        ToolExecutionContext context = request.context();
        String skillKey = context.getSkillKey();
        if (Strings.isBlank(skillKey) || context.approvedWrite()) {
            return Optional.empty();
        }

        CallView call = callViewOf(request, skillKey);
        List<Notice> notices = new ArrayList<>();
        for (ToolGuard guard : guards) {
            try {
                GuardVerdict verdict = guard.check(call);
                Denial denied = verdict.denial();
                if (Objects.nonNull(denied)) {
                    traceDenied(skillKey, request.toolName(), call.pin(), denied.code());
                    noteDenial(context.scope(), request.toolName(), denied.lookup());
                    RuntimeErrorCode errorCode = denied.lookup()
                        ? RuntimeErrorCode.GUARD_LOOKUP
                        : RuntimeErrorCode.GUARD_DENIED;
                    return Optional.of(Observation.rejected(
                        errorCode, denied.message(), denied.nextStep(), denied.code()));
                }

                notices.addAll(verdict.notices());
            } catch (RuntimeException ex) {
                log.error("[GuardInterceptor] tool guard unavailable skillKey={} tool={}",
                    skillKey, request.toolName(), ex);
                traceDenied(skillKey, request.toolName(), call.pin(), RuntimeErrorCode.GUARD_UNAVAILABLE.name());
                return Optional.of(Observation.rejected(
                    RuntimeErrorCode.GUARD_UNAVAILABLE,
                    ModelHint.GUARD_UNAVAILABLE.text(),
                    ModelHint.NEXT_RETRY.text()
                ));
            }
        }

        // 全部放行：警告交给写闸门（存入待确认动作）或调用后的过程与观测
        release(context.scope(), request.toolName());
        request.notices(notices);
        return Optional.empty();
    }

    /**
     * 记下拦截便签：补查只记补查；拒绝记拒绝并清补查，由用户决定如何处理。
     *
     * @param scope    节点作用域
     * @param toolName 被拦下的工具名
     * @param lookup   是否为补查
     */
    private static void noteDenial(NodeScope scope, String toolName, boolean lookup) {
        if (lookup) {
            scope.note(NodeNote.GUARD_LOOKUP, toolName);
            return;
        }

        scope.note(NodeNote.GUARD_DENIAL, toolName);
        scope.note(NodeNote.GUARD_LOOKUP, null);
    }

    /**
     * 被拦下的工具放行后清除对应便签；其他工具的便签不动。
     *
     * @param scope    节点作用域
     * @param toolName 放行的工具名
     */
    private static void release(NodeScope scope, String toolName) {
        if (toolName.equals(scope.note(NodeNote.GUARD_DENIAL))) {
            scope.note(NodeNote.GUARD_DENIAL, null);
        }

        if (toolName.equals(scope.note(NodeNote.GUARD_LOOKUP))) {
            scope.note(NodeNote.GUARD_LOOKUP, null);
        }
    }

    /**
     * 组装只读调用视图：参数与来源为副本，calls 含本节点与上游已成功的调用及其抽取。
     *
     * @param request  本次请求
     * @param skillKey 当前技能键（已非空白）
     * @return 调用视图
     */
    private CallView callViewOf(ToolInvokeRequest request, String skillKey) {
        ToolExecutionContext context = request.context();
        JsonNode arguments = request.args().deepCopy();
        Map<String, SourceType> sources = new LinkedHashMap<>();
        for (Map.Entry<String, Source> entry : request.argSources().entrySet()) {
            sources.put(entry.getKey(), entry.getValue().type());
        }

        List<Call> calls = evidenceReader.nodeCalls(context);
        Skill skill = context.getSkill();
        String pin = Objects.isNull(skill) ? null : skill.pin();
        Long ownerId = ConversationOwner.current().ownerId();
        String operator = Objects.isNull(ownerId) ? null : Long.toString(ownerId);
        return new CallView(skillKey, request.toolName(), arguments, sources, pin, request.callId(), calls, operator,
            requireOwner(context));
    }

    /**
     * 从本轮图帧读取智能体归属（装载技能包时已写入）；缺失时视为 Studio 依赖不可用。
     *
     * @param context 工具执行上下文
     * @return 智能体归属
     */
    private static AgentOwner requireOwner(ToolExecutionContext context) {
        AgentOwner owner = context.getFrame().owner();
        if (Objects.isNull(owner)) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "agent-studio");
        }

        return owner;
    }

    /**
     * 输出拦下轨迹：不含参数原值。
     *
     * @param skillKey 技能键
     * @param tool     工具名
     * @param pin      版本标记；可空
     * @param code     拒绝码或 {@code GUARD_UNAVAILABLE}
     */
    private static void traceDenied(String skillKey, String tool, @Nullable String pin, String code) {
        Trace.at(TraceStage.TOOL, "guard_denied")
            .kv("skillKey", skillKey)
            .kv("tool", tool)
            .kv("pin", pin)
            .kv("code", code)
            .warn();
    }
}
