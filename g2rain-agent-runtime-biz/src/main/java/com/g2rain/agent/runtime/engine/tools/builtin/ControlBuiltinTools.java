package com.g2rain.agent.runtime.engine.tools.builtin;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.task.CheckpointType;
import com.g2rain.agent.runtime.domain.state.task.HaltReason;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.finish.NodeFinisher;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.support.tool.BuiltinArg;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.agent.runtime.support.tool.BuiltinToolKind;
import com.g2rain.agent.runtime.support.tool.BuiltinTools;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 控流内置工具：追问、审批、委派、完成、跳过、失败。
 *
 * <p>模型在节点内循环里调用；实现从 Spring ToolContext 取出本仓执行上下文后改节点状态。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Component
@RequiredArgsConstructor
public class ControlBuiltinTools implements BuiltinTools {

    /**
     * 节点收口：finish 门槛、落产出与实体沉淀。
     */
    private final NodeFinisher nodeFinisher;

    /**
     * 委派深度上限。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 读本节点与上游节点的成功证据：跳过须有查询依据。
     */
    private final EvidenceReader evidenceReader;

    /**
     * 向用户追问（含补参）。
     *
     * <p>停顿原因由 {@link HaltResolver} 判定，没有依据时拒绝；有补查待完成时拒绝。当前节点改为挂起（SUSPENDED）
     * 并记下追问检查点（FOLLOW_UP）：问题、停顿原因、待补参数与快捷建议；请用户决定如何处理时不带待补参数。
     * 人回复后运行时再续跑本节点循环。{@code expectedFields} 未传或 null 视为空列表。
     * 例：{@code followUp("请补充收货地址", List.of("address"), List.of("家里"), toolContext)}</p>
     *
     * @param question       追问文案，会回给用户看
     * @param expectedFields 待补参数名列表；可空，空则当空列表
     * @param suggestions    快捷气泡建议文案；可空
     * @param toolContext    Spring AI 工具上下文，内含本节点执行现场
     * @return 控流后的节点状态名与追问文案
     */
    @Tool(
        name = "builtin_node_follow_up",
        description = """
            向用户提问并挂起本节点，用户回复后从这里继续。缺少只有用户能提供的信息（如名称、正文、要选哪一个）时调用；能通过查询得到的信息不问。写操作是否执行由平台的确认流程处理，不用它口头确认。question 是给用户看的问题；有待补的参数时在 expectedFields 列出参数名；有可选项时放进 suggestions，用户可以直接点选。
            """
    )
    @SuppressWarnings("UnusedReturnValue")
    @BuiltinToolKind(category = BuiltinToolCategory.CONTROL, action = BuiltinToolAction.ASK, step = RuntimeMessage.STEP_ASK)
    public NodeActionResult followUp(@BuiltinArg(role = BuiltinArg.Role.QUESTION) @ToolParam(description = "给用户看的问题") String question,
                                     @BuiltinArg(role = BuiltinArg.Role.FIELDS) @ToolParam(required = false, description = "问题要补的参数名") @Nullable List<String> expectedFields,
                                     @ToolParam(required = false, description = "供用户直接点选的候选回答") @Nullable List<String> suggestions,
                                     ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        // 模型偶尔把换行多转义一次，面向用户的文案先还原
        question = RuntimeUtils.unescapeLiteral(question);
        HaltResolver.requireNoLookup(ctx);
        List<String> asked = Objects.requireNonNullElse(expectedFields, List.of());
        HaltReason reason = HaltResolver.followUp(ctx, asked);
        // 请用户决定如何处理时没有参数可补：不带待补参数，回复也不按用户来源认定任何参数
        List<String> fields = reason == HaltReason.DENIED ? List.of() : asked;
        rejectAnswered(ctx, question, fields);
        // 用户的回复即决定，挂起后不再限制失败与其他写操作
        ctx.scope().note(NodeNote.GUARD_DENIAL, null);
        ctx.applyFollowUp(question, reason, fields, suggestions);
        return new NodeActionResult(ctx.getNodeStatus().name(), question);
    }

    /**
     * 请求用户批准被写闸拦下的那次写调用。
     *
     * <p>直接取写闸记下的待批调用；没有便签则拒绝。待批动作取闸门记下的绑定后参数与摘要，
     * 节点改为挂起（SUSPENDED）并记下审批检查点（APPROVAL）；人确认后由运行时派发。
     * 例：{@code approval("将改订单地址", toolContext)}</p>
     *
     * @param summary     给人看的审批摘要
     * @param toolContext Spring AI 工具上下文，内含本节点执行现场
     * @return 控流后的节点状态名与摘要
     */
    @Tool(
        name = "builtin_node_approval",
        description = """
            申请用户批准刚被平台拦下的写操作，节点挂起，用户批准后由平台执行该次调用。只在调用写工具后平台返回需要确认时使用；调用写工具之前不提前申请。summary 用一句话说明将要做的事，展示在确认卡片上。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.CONTROL, action = BuiltinToolAction.APPROVAL, step = RuntimeMessage.STEP_APPROVAL)
    public NodeActionResult approval(@ToolParam(description = "一句话说明将要做的事，展示给用户确认") String summary,
                                     ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        summary = RuntimeUtils.unescapeLiteral(summary);
        PendingAction gated = gatedWrite(ctx);
        ctx.scope().note(NodeNote.GATED_WRITE, null);
        ctx.applyApproval(summary, gated);
        return new NodeActionResult(ctx.getNodeStatus().name(), summary);
    }

    /**
     * 委派前置步骤：插入子节点先跑，当前节点进入等待委派（WAITING_DELEGATE）。
     *
     * <p>{@code skillKey} 必须在本节点可委派技能目录内，且不超过委派深度上限。
     * 子节点 READY，父依赖子；子完成后唤醒父继续。同一失败/取消/跳过的委派不可原样再插。
     * 例：{@code delegate("lookup_address", "先查出收货地址", toolContext)}</p>
     *
     * @param skillKey    前置步骤技能键
     * @param objective   前置步骤说明；可空
     * @param toolContext Spring AI 工具上下文，内含本节点执行现场
     * @return 控流后的节点状态名与技能键
     */
    @Tool(
        name = "builtin_node_delegate",
        description = """
            把一个独立的前置步骤交给另一个技能先完成：插入前置节点，本节点等待，前置节点完成后本节点继续，并能读取它的结果。本节点需要的数据由另一个技能负责、且本节点的工具查不到时调用。skillKey 只能取 node_goal 的 delegateCatalog 中列出的技能；失败、取消或跳过的委派不能原样再发起。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.CONTROL, action = BuiltinToolAction.DELEGATE, step = RuntimeMessage.STEP_DELEGATE)
    public NodeActionResult delegate(@BuiltinArg(role = BuiltinArg.Role.SUBJECT) @ToolParam(description = "要委派的技能键，取自 delegateCatalog") String skillKey,
                                     @ToolParam(required = false, description = "前置步骤要完成什么，一句话") @Nullable String objective,
                                     ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        delegate(ctx, skillKey, objective);
        return new NodeActionResult(ctx.getNodeStatus().name(), skillKey);
    }

    /**
     * 本节点完成：结束本节点循环。
     *
     * <p>有补查待完成时拒绝。先过 finish 门槛（必填产出、节点完成目标等）。通过则节点标 DONE、落下 output，并沉淀实体候选。
     * 未达标只记下拒绝原因，节点状态不变，循环可继续。{@code output} 写判断与汇总，列表用 {@code tables} 引用证据。
     * 例：{@code finish("共 2 条待发货订单", List.of(new TableRef("e1", "data.list", "待发货", List.of(new TableRef.Column("name", "名称")))), toolContext)}</p>
     *
     * @param output      节点正式产出
     * @param tables      用表格展示的列表引用；可空
     * @param toolContext Spring AI 工具上下文，内含本节点执行现场
     * @return 控流后的节点状态名；finish 被拒时 message 为拒绝原因，通过时 message 为空
     */
    @Tool(
        name = "builtin_node_finish",
        description = """
            结束本节点并标记完成。节点目标已达成时调用；平台会检查完成条件（如完成目标是否已调用成功），不满足时拒绝并给出下一步。output 直接回答用户的问题，并写明需要注意的点，不能为空。数字只写数据中直接给出的，不自己数或推算。tables 引用对应的证据，系统会把完整数据作为表格附在答复后面；只用于 output 中没有逐条列出的列表。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.CONTROL, action = BuiltinToolAction.FINISH, step = RuntimeMessage.STEP_FINISH)
    public NodeActionResult finish(@ToolParam(description = "直接回答用户的问题，并写明需要注意的点") String output,
                                   @ToolParam(required = false, description = "作为表格附在答复后的数据，已经写进 output 的列表不再填。每项给出证据 evidenceId、数据所在的 path、表格标题 title 与要显示的列 columns。columns 每项的 field 为数据中的字段名，title 为给用户看的列名；只列用户关心的字段，不列内部主键和长正文")
                                   @Nullable List<TableRef> tables,
                                   ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        HaltResolver.requireNoLookup(ctx);
        nodeFinisher.finish(ctx, RuntimeUtils.unescapeLiteral(output), tables);
        return new NodeActionResult(ctx.getNodeStatus().name(), ctx.getFinishRejectedReason());
    }

    /**
     * 本节点跳过：查询结果表明目标写操作不需要执行，结束本节点循环并标记 SKIPPED。
     *
     * <p>须有完成目标且尚未写成功，并有本节点或上游节点成功且非空的查询作为依据，否则拒绝。
     * 原因作为节点结论，下游照常读取本节点的查询证据。
     * 例：{@code skip("《使用说明》已存在，无需创建", toolContext)}</p>
     *
     * @param reason      不需要执行的原因，会回给用户看
     * @param toolContext Spring AI 工具上下文，内含本节点执行现场
     * @return 控流后的节点状态名与原因
     */
    @Tool(
        name = "builtin_node_skip",
        description = """
            结束本节点并标记跳过。只用于有完成目标的节点：查询结果表明这个写操作不需要执行（如要创建的对象已存在）时调用。要有本节点或上游节点成功且非空的查询结果作为依据，否则会被拒绝。reason 写明依据，会展示给用户。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.CONTROL, action = BuiltinToolAction.SKIP, step = RuntimeMessage.STEP_SKIP)
    public NodeActionResult skip(@ToolParam(description = "不需要执行的依据，展示给用户") String reason, ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        reason = RuntimeUtils.unescapeLiteral(reason);
        HaltResolver.requireNoLookup(ctx);
        requireSkippable(ctx);
        ctx.scope().note(NodeNote.GATED_WRITE, null);
        ctx.applySkip(reason);
        return new NodeActionResult(ctx.getNodeStatus().name(), reason);
    }

    /**
     * 本节点失败：结束本节点循环并标记 FAILED。
     *
     * <p>有补查待完成、或有前置条件拒绝待用户决定时拒绝（后者须追问用户）。写入失败原因并清停顿原因。
     * 后续调度按失败节点处理，不再续跑本循环。
     * 例：{@code fail("下游接口超时", toolContext)}</p>
     *
     * @param reason      失败原因
     * @param toolContext Spring AI 工具上下文，内含本节点执行现场
     * @return 控流后的节点状态名与失败原因
     */
    @Tool(
        name = "builtin_node_fail",
        description = """
            结束本节点并标记失败。节点目标无法完成、用户也无法通过补充信息解决时调用，例如业务系统返回无法补救的错误、前置对象不存在且本技能不能创建。能由用户补充或选择解决的情况用 builtin_node_follow_up。reason 写原因和用户可以怎么做，会展示给用户。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.CONTROL, action = BuiltinToolAction.FAIL, step = RuntimeMessage.STEP_FAIL)
    public NodeActionResult fail(@ToolParam(description = "失败原因和用户可以怎么做，展示给用户") String reason, ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        reason = RuntimeUtils.unescapeLiteral(reason);
        HaltResolver.requireNoLookup(ctx);
        HaltResolver.requireNoDecision(ctx);
        ctx.applyFail(reason);
        return new NodeActionResult(ctx.getNodeStatus().name(), reason);
    }

    /**
     * 控流工具统一回包：节点状态名 + 可选说明。
     *
     * @param nodeStatus 控流后的节点状态名
     * @param message    追问文案 / 摘要 / 技能键 / 拒绝原因等；可空
     */
    public record NodeActionResult(String nodeStatus, @Nullable String message) {

    }

    /**
     * 插入子节点并让父节点等待委派。
     *
     * @param ctx       节点执行现场
     * @param skillKey  子步骤技能键
     * @param objective 子目标说明；可空
     */
    private void delegate(ToolExecutionContext ctx, String skillKey, @Nullable String objective) {
        TaskNode child = insertDelegateChild(ctx, skillKey, objective);
        // 记下在等的子节点，父节点进入等待委派
        ctx.scope().note(NodeNote.AWAITING, child.getNodeId());
        ctx.applyWaitingDelegate();
    }

    /**
     * 校验委派条件后插入前置子节点。
     *
     * @param ctx       节点执行现场
     * @param skillKey  子步骤技能键
     * @param objective 子目标说明；可空
     * @return 新插入的子节点
     */
    private TaskNode insertDelegateChild(ToolExecutionContext ctx, String skillKey, @Nullable String objective) {
        List<String> catalog = ctx.getDelegatableSkillKeys();
        String catalogHint = ModelHint.NEXT_DELEGATE.text("skills", String.join("、", catalog));
        if (Strings.isBlank(skillKey)) {
            throw new ToolRejectedException(RuntimeErrorCode.SKILL_NOT_FOUND, catalogHint, ModelHint.ARG_SKILL_KEY_BLANK.text());
        }

        if (!catalog.contains(skillKey.trim())) {
            throw new ToolRejectedException(RuntimeErrorCode.DELEGATE_FORBIDDEN, catalogHint, skillKey);
        }

        TaskGraph graph = ctx.getGraph();
        TaskNode parent = graph.find(ctx.getNodeId());
        if (Objects.isNull(parent)) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "parent");
        }

        if (parent.getDelegateDepth() + 1 > runtimeProperties.getState().getDelegateMaxDepth()) {
            throw new ToolRejectedException(RuntimeErrorCode.DELEGATE_FORBIDDEN, ModelHint.NEXT_NO_DELEGATE.text(), ModelHint.DELEGATE_DEPTH_EXCEEDED.text());
        }

        // 同一目标已失败、取消或跳过时不再委派
        if (graph.delegatedBefore(parent.getNodeId(), skillKey, objective)) {
            throw new ToolRejectedException(RuntimeErrorCode.DELEGATE_REPEATED, ModelHint.NEXT_NO_DELEGATE.text(), skillKey);
        }

        return graph.delegate(parent.getNodeId(), skillKey, objective);
    }

    /**
     * 跳过须有依据，否则拒绝：节点有完成目标、目标尚未写成功、本节点或上游节点有成功且非空的查询。
     *
     * @param ctx 节点执行现场
     */
    private void requireSkippable(ToolExecutionContext ctx) {
        String target = ctx.getTarget();
        if (Objects.isNull(target)) {
            throw new ToolRejectedException(RuntimeErrorCode.SKIP_UNGROUNDED, ModelHint.NEXT_FINISH.text(),
                ModelHint.SKIP_NO_TARGET.text());
        }

        if (ctx.scope().evidence().stream().anyMatch(head -> target.equals(head.toolName()) && head.done())) {
            throw new ToolRejectedException(RuntimeErrorCode.SKIP_UNGROUNDED, ModelHint.NEXT_FINISH.text(),
                ModelHint.SKIP_TARGET_DONE.text());
        }

        boolean grounded = evidenceReader.successfulEvidenceNewestFirst(ctx).stream()
            .map(EvidenceReader.OwnedEvidence::head)
            .anyMatch(head -> head.sideEffect() != SideEffect.WRITE && !Boolean.TRUE.equals(head.empty()));
        if (!grounded) {
            throw new ToolRejectedException(RuntimeErrorCode.SKIP_UNGROUNDED, ModelHint.NEXT_SKIP.text(),
                ModelHint.SKIP_NO_BASIS.text());
        }
    }

    /**
     * 本轮刚回答过的追问被原样再问时拒绝：问题与待补参数都相同，说明模型没用上回答。
     *
     * @param ctx            节点执行现场
     * @param question       追问文案
     * @param expectedFields 待补参数名
     */
    private static void rejectAnswered(ToolExecutionContext ctx, String question, List<String> expectedFields) {
        boolean repeated = ctx.getFrame().turn().resumed()
            .filter(answered -> answered.getType() == CheckpointType.FOLLOW_UP)
            .filter(answered -> Objects.equals(Strings.trim(answered.getQuestion()), Strings.trim(question)))
            .filter(answered -> Set.copyOf(answered.getExpectedFields()).equals(Set.copyOf(expectedFields)))
            .isPresent();
        if (repeated) {
            throw new ToolRejectedException(RuntimeErrorCode.FOLLOW_UP_ANSWERED, ModelHint.NEXT_USE_ANSWER.text(),
                Strings.defaultIfBlank(ctx.getFrame().userInputWithAttachments(), ""));
        }
    }

    /**
     * 取写闸记下的待批调用。
     *
     * <p>没有被拦下的记录时提示先调用写工具。</p>
     *
     * @param ctx 节点执行现场
     * @return 被拦下的调用（callId + 绑定后参数 + 摘要）
     */
    private static PendingAction gatedWrite(ToolExecutionContext ctx) {
        PendingAction gated = ctx.scope().note(NodeNote.GATED_WRITE);

        if (Objects.isNull(gated)) {
            throw new ToolRejectedException(RuntimeErrorCode.APPROVAL_NOT_GATED, ModelHint.NEXT_CALL_WRITE.text());
        }

        return gated;
    }
}
