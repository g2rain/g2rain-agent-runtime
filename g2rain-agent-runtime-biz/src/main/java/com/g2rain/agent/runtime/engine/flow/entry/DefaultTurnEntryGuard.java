package com.g2rain.agent.runtime.engine.flow.entry;

import com.g2rain.agent.runtime.client.AgentProfiles;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.entry.EntryResult;
import com.g2rain.agent.runtime.domain.entry.RejectedReply;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.CheckpointType;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.agent.studio.enums.ResourceStatus;
import com.g2rain.agent.studio.vo.AgentCatalogItemVo;
import com.g2rain.agent.studio.vo.SkillDigestVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 默认本轮入口闸门：按活动任务与断点决定受理、拒回、换 Agent 或强制续跑。
 *
 * <p>任务身份取自会话 {@code activeTaskId}。请求显式携带恢复动作，或断点有安全默认动作（补参回复）时走断点协议；
 * 审批与回查断点只认显式动作，仅有文字时交给意图分类；审批超过 {@code reconfirm-after} 时改走普通受理重新判断。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Component
@RequiredArgsConstructor
public final class DefaultTurnEntryGuard implements TurnEntryGuard {

    /**
     * 校验请求显式指定的 Agent 是否存在且启用。
     */
    private final AgentProfiles agentProfiles;

    /**
     * 读取审批重新确认时限 {@code state.reconfirm-after}；调用期间只读。
     */
    private final RuntimeProperties properties;

    /**
     * 校验本轮入口并返回分流结论。
     *
     * <p>显式 Agent 不合法立即拒回。无活动任务或任务未挂起则普通受理。
     * 挂起且 Agent 与任务绑定不一致则换人；审批过期则退回受理；未带动作时补参断点按 REPLY 续跑，
     * 审批与回查断点有文字则退回受理；其余按断点白名单解析恢复动作。</p>
     *
     * @param context 本轮上下文（至少已带请求与会话视图）
     * @return 入口结论（accept / reject / switchAgent / continueSuspended）
     */
    @Override
    public EntryResult guard(TurnContext context) {
        TurnRequest request = context.getRequest();
        TurnScope turn = context.getTurn();
        String conversationId = turn.conversation().conversationId();

        Long agentId = request.getAgentId();
        EntryResult agentReject = validateExplicitAgent(conversationId, agentId);
        if (Objects.nonNull(agentReject)) {
            return agentReject;
        }

        String skillKey = request.getSkillKey();
        Long skillRevisionId = request.getSkillRevisionId();
        String taskId = turn.conversation().activeTaskId();
        ResumeAction requested = request.getAction();
        // 带了确认/拒绝/取消，但现场没有可恢复断点：直接拒回，避免空跑协议
        if (isCheckpointAction(requested) && !hasLiveCheckpoint(turn, taskId)) {
            return EntryResult.reject(RejectedReply.notice(conversationId, Strings.blankToNull(taskId),
                RuntimeMessage.NOTHING_PENDING.text()));
        }

        if (Strings.isBlank(taskId) || turn.task().isEmpty()) {
            return acceptOpening(agentId, skillKey, skillRevisionId);
        }

        TaskMetadata metadata = turn.task().orElseThrow();
        if (!isSuspended(metadata, turn)) {
            return acceptOpening(agentId, skillKey, skillRevisionId);
        }

        TaskCheckpoint checkpoint = turn.checkpoint().orElse(null);
        if (Objects.isNull(checkpoint)) {
            return EntryResult.reject(RejectedReply.failed(conversationId, taskId, RuntimeMessage.TASK_GONE.text()));
        }

        String focusNodeId = metadata.getCurrentNodeId();
        Long boundAgentId = metadata.getAgentId();
        // 请求 Agent 与挂起任务绑定不一致：换人而不是在旧 Agent 上续跑
        if (Objects.nonNull(agentId) && Objects.nonNull(boundAgentId) && !Objects.equals(agentId, boundAgentId)) {
            validateForcedSkill(agentId, skillKey);
            validateSkillRevision(agentId, skillRevisionId);
            return EntryResult.switchAgent(agentId, focusNodeId, checkpoint);
        }

        // 审批过期：不强制续跑，交给后续意图分类重新确认
        if (approvalExpired(metadata, checkpoint)) {
            return acceptOpening(agentId, skillKey, skillRevisionId);
        }

        if (Objects.isNull(request.getAction())) {
            // 断点有安全默认动作（FOLLOW_UP → REPLY）时直接续跑，用户输入即回复内容
            ResumeAction implied = resolveAction(null, checkpoint);
            if (Objects.nonNull(implied)) {
                return answersFollowUp(implied, checkpoint, request.getUserInput())
                    ? acceptOpening(agentId, skillKey, skillRevisionId)
                    : EntryResult.continueSuspended(agentId, focusNodeId, checkpoint, implied);
            }

            // 审批与回查没有安全默认动作：有文字交给意图判断，无文字要求显式选择
            if (Strings.isNotBlank(request.getUserInput())) {
                return acceptOpening(agentId, skillKey, skillRevisionId);
            }

            return EntryResult.reject(RejectedReply.failed(conversationId, taskId, RuntimeMessage.ACTION_MISSING.text()));
        }

        ResumeAction action = resolveAction(request.getAction(), checkpoint);
        if (Objects.isNull(action)) {
            return EntryResult.reject(RejectedReply.failed(conversationId, taskId, RuntimeMessage.ACTION_MISSING.text()));
        }

        String actionError = validateAction(action, checkpoint);
        if (Objects.nonNull(actionError)) {
            return EntryResult.reject(RejectedReply.failed(conversationId, taskId, actionError));
        }

        if (answersFollowUp(action, checkpoint, request.getUserInput())) {
            return acceptOpening(agentId, skillKey, skillRevisionId);
        }

        return EntryResult.continueSuspended(agentId, focusNodeId, checkpoint, action);
    }

    /**
     * 可能开新任务的受理：先校验指定技能与修订，再返回受理结论。
     *
     * @param agentId         显式 Agent id；可空
     * @param skillKey        指定技能键；可空
     * @param skillRevisionId 指定技能修订；可空
     * @return 受理结论
     */
    private EntryResult acceptOpening(@Nullable Long agentId, @Nullable String skillKey, @Nullable Long skillRevisionId) {
        validateForcedSkill(agentId, skillKey);
        validateSkillRevision(agentId, skillRevisionId);
        return EntryResult.accept(agentId);
    }

    /**
     * 是否为带文字的追问回复。
     *
     * <p>这类回复不强制续跑，交给意图分类：可能是回答追问（续跑），也可能是放弃（取消任务）或改办别的事。</p>
     *
     * @param action     本次恢复动作
     * @param checkpoint 当前断点
     * @param userInput  用户输入；可空
     * @return 回复追问且有文字时为 {@code true}
     */
    private static boolean answersFollowUp(ResumeAction action, TaskCheckpoint checkpoint, @Nullable String userInput) {
        return action == ResumeAction.REPLY && checkpoint.getType() == CheckpointType.FOLLOW_UP
            && Strings.isNotBlank(userInput);
    }

    /**
     * 判断请求是否显式携带断点恢复动作。
     *
     * @param action 请求中的恢复动作
     * @return 为确认、拒绝或取消时返回 {@code true}
     */
    private static boolean isCheckpointAction(@Nullable ResumeAction action) {
        return action == ResumeAction.CONFIRM || action == ResumeAction.REJECT || action == ResumeAction.CANCEL;
    }

    /**
     * 判断任务是否同时具备可恢复状态和未消费断点。
     *
     * @param turn   当前会话视图
     * @param taskId 当前任务 id
     * @return 存在可用断点时返回 {@code true}
     */
    private static boolean hasLiveCheckpoint(TurnScope turn, @Nullable String taskId) {
        if (Strings.isBlank(taskId) || turn.task().isEmpty()) {
            return false;
        }

        return isSuspended(turn.task().orElseThrow(), turn) && turn.checkpoint().isPresent();
    }

    /**
     * 任务是否处于挂起：存在未消费断点，或元数据状态为 SUSPENDED。
     *
     * @param metadata 当前任务元数据
     * @param turn     当前会话视图
     * @return 可按挂起协议处理时返回 {@code true}
     */
    private static boolean isSuspended(TaskMetadata metadata, TurnScope turn) {
        return turn.checkpoint().isPresent() || TaskStatus.isSuspended(metadata.getStatus());
    }

    /**
     * 判断审批断点是否超过重新确认时限。
     *
     * <p>仅 APPROVAL 生效。超过时限后入口改为普通受理，由意图分类重新询问，而不是直接续跑待批工具。</p>
     *
     * @param metadata   当前任务元数据，读取 {@code suspendedAt}
     * @param checkpoint 当前断点
     * @return 超过时限时返回 {@code true}
     */
    private boolean approvalExpired(TaskMetadata metadata, TaskCheckpoint checkpoint) {
        if (checkpoint.getType() != CheckpointType.APPROVAL) {
            return false;
        }

        Long suspendedAt = metadata.getSuspendedAt();
        if (Objects.isNull(suspendedAt)) {
            return false;
        }

        long limit = properties.getState().getReconfirmAfter().toMillis();
        if (System.currentTimeMillis() - suspendedAt <= limit) {
            return false;
        }

        Trace.at(TraceStage.ENTRY, "approval_expired").kv("taskId", metadata.getTaskId()).warn();
        return true;
    }

    /**
     * 校验请求显式指定的 Agent 是否存在且处于启用状态。
     *
     * @param conversationId 会话 id
     * @param agentId        显式 Agent id
     * @return 校验失败时返回拒绝结果，否则返回 {@code null}
     */
    private @Nullable EntryResult validateExplicitAgent(String conversationId, @Nullable Long agentId) {
        if (Objects.isNull(agentId)) {
            return null;
        }

        AgentCatalogItemVo profile = agentProfiles.resolveProfile(agentId);
        if (Objects.isNull(profile)) {
            return EntryResult.reject(RejectedReply.failed(conversationId, null, RuntimeMessage.AGENT_MISSING.text()));
        }

        if (!ResourceStatus.ACTIVE.name().equals(profile.getStatus())) {
            return EntryResult.reject(RejectedReply.failed(conversationId, null, RuntimeMessage.AGENT_DISABLED.text()));
        }

        return null;
    }

    /**
     * 校验指定技能：须同时给出 Agent，且技能属于该数字员工的启用技能。
     *
     * <p>空白 {@code skillKey} 跳过。只在可能开新任务的受理路径调用；续跑挂起任务时不调用。</p>
     *
     * @param agentId  显式 Agent id；可空
     * @param skillKey 指定技能键；可空
     */
    private void validateForcedSkill(@Nullable Long agentId, @Nullable String skillKey) {
        if (Strings.isBlank(skillKey)) {
            return;
        }

        if (Objects.isNull(agentId)) {
            throw new BusinessException(SystemErrorCode.PARAM_REQUIRED, "agentId");
        }

        String key = skillKey.trim();
        for (SkillDigestVo digest : agentProfiles.requireSkillDigest(agentId)) {
            if (key.equals(Strings.blankToNull(digest.getSkillKey()))) {
                return;
            }
        }

        throw new BusinessException(RuntimeErrorCode.SKILL_NOT_OF_AGENT, key);
    }

    /**
     * 校验指定技能修订：须同时给出 Agent。
     *
     * <p>未给出修订时跳过。只在可能开新任务的受理路径调用；续跑挂起任务时不调用。</p>
     *
     * @param agentId         显式 Agent id；可空
     * @param skillRevisionId 指定技能修订；可空
     */
    private void validateSkillRevision(@Nullable Long agentId, @Nullable Long skillRevisionId) {
        if (Objects.isNull(skillRevisionId)) {
            return;
        }

        if (Objects.isNull(agentId)) {
            throw new BusinessException(SystemErrorCode.PARAM_REQUIRED, "agentId");
        }
    }

    /**
     * 解析恢复动作；未显式提供时尝试使用断点允许的默认动作。
     *
     * @param action     请求显式动作
     * @param checkpoint 当前断点
     * @return 可执行动作；没有合法默认动作时返回 {@code null}
     */
    private static @Nullable ResumeAction resolveAction(@Nullable ResumeAction action, TaskCheckpoint checkpoint) {
        if (Objects.nonNull(action)) {
            return action;
        }

        ResumeAction candidate = checkpoint.getType().defaultResumeAction();
        if (Objects.isNull(candidate)) {
            return null;
        }

        if (isAllowed(candidate, checkpoint.getAllowedActions())) {
            return candidate;
        }

        return null;
    }

    /**
     * 校验恢复动作是否存在并被当前断点允许。
     *
     * @param action     待校验动作
     * @param checkpoint 当前断点
     * @return 错误文案；校验通过时返回 {@code null}
     */
    private static @Nullable String validateAction(@Nullable ResumeAction action, TaskCheckpoint checkpoint) {
        if (Objects.isNull(action)) {
            return RuntimeMessage.ACTION_MISSING.text();
        }

        if (!isAllowed(action, checkpoint.getAllowedActions())) {
            return RuntimeMessage.ACTION_DENIED.text();
        }

        return null;
    }

    /**
     * 判断动作是否在断点白名单内。
     *
     * @param action  待判断动作
     * @param allowed 断点允许的动作集合
     * @return 白名单包含动作时返回 {@code true}
     */
    private static boolean isAllowed(ResumeAction action, @Nullable List<ResumeAction> allowed) {
        return Objects.nonNull(allowed) && allowed.contains(action);
    }
}
