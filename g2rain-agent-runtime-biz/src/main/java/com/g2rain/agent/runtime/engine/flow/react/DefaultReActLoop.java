package com.g2rain.agent.runtime.engine.flow.react;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.domain.react.ReActLoopContext;
import com.g2rain.agent.runtime.domain.react.ReActLoopResult;
import com.g2rain.agent.runtime.domain.state.NodeNoteKey;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.MessageType;
import com.g2rain.agent.runtime.domain.state.progress.StepStage;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.Outcome;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.ToolInvoker;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.engine.tools.finish.NodeFinisher;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.support.ArgsBrief;
import com.g2rain.agent.runtime.support.ToolCallbacks;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.schema.ChatCompletionUsage;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ChatToolCall;
import com.g2rain.model.nexus.schema.ChatToolCallFunction;
import com.g2rain.model.nexus.support.ChatMessages;
import com.g2rain.model.nexus.support.OpenAiChatClientConverter;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * DefaultReActLoop：默认节点内循环。
 * <p>
 * 每轮：刷新进展 → 组提示 → 调模型 → 执行工具；遇控流退出、自动完成、停滞超限或轮次用尽则收口。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Component
@RequiredArgsConstructor
public class DefaultReActLoop implements ReActLoop {

    /**
     * 解析工具入参。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 模型结束原因：发起工具调用（大小写不敏感比较）。
     */
    private static final String FINISH_TOOL_CALLS = "tool_calls";

    /**
     * 上下文过长后压缩重试。
     */
    private static final String EVENT_OVERFLOW_RETRY = "context_overflow_retry";

    /**
     * 运行时配置：最大轮次、无进展上限、是否自动完成等。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 模型网关：只负责推理，不在网关侧执行工具。
     */
    private final ModelGateway modelGateway;

    /**
     * 工具调用器。
     */
    private final ToolInvoker toolInvoker;

    /**
     * 运行时状态门面：每轮 flush。
     */
    private final RuntimeStateFacade stateFacade;

    /**
     * 提示组装：把节点现场投影成模型请求。
     */
    private final PromptAssembler promptAssembler;

    /**
     * 证据读取：上游节点的查询结果。
     */
    private final EvidenceReader evidenceReader;

    /**
     * 执行步骤的记录与推送。
     */
    private final StepEvents stepEvents;

    /**
     * 节点收口：returnDirect 命中时与 finish 共用完成门槛。
     */
    private final NodeFinisher nodeFinisher;

    /**
     * 调用模型前编辑节点历史，超预算时旧轮次换成存根。
     */
    private final HistoryCompactor historyCompactor;

    /**
     * 跑节点内循环直至控流退出、停滞超限或轮次用尽。
     *
     * @param context 循环上下文（帧、节点、可变历史、工具表）
     * @return 循环结果（节点态、文案、挂起信息）
     */
    @Override
    public ReActLoopResult run(ReActLoopContext context) {
        int maxRounds = Math.max(1, runtimeProperties.getReact().getMaxRounds());
        int maxStall = Math.max(1, runtimeProperties.getReact().getMaxNoProgressRounds());

        // 调用方传入的可变历史；本循环就地追加 assistant / tool / 提醒
        List<ChatMessage> history = context.historyMessages();
        List<ToolCallback> toolCallbacks = context.toolCallbacks();

        // 控流内置工具经此改节点状态；循环主线只读，不直接调 NodeControl（自动完成除外）
        ToolExecutionContext toolContext = new ToolExecutionContext(
            context.frame(), context.node(), context.scope()
        );
        JsonNode platform = context.frame().turn().platform().toJson();
        // 上游节点在本节点运行期间不再变化，循环外取一次
        var upstream = evidenceReader.upstreamExtracts(toolContext);

        // 连续无进展计数
        StallTracker stall = new StallTracker();
        // 最近一次未成功调用返回给模型的说明；模型调用格式无效时重申给它，成功后清空
        String lastUnsuccessful = null;

        for (int round = 0; round < maxRounds; round++) {
            // 轮次按节点累计（跨轮续跑接着数），与消息、工具调用记录同一计数；下一轮开始时上一轮自动完成
            context.scope().round();
            int nodeRound = context.scope().rounds();
            stepEvents.start(StepStage.ROUND, RuntimeMessage.STEP_ROUND.text("n", String.valueOf(nodeRound)),
                context.nodeId(), nodeRound);
            // 调模型前先刷热态，崩溃后能按当前轮次恢复
            stateFacade.flush(context.frame().turn());

            // 本轮可见工具：没有被拦下待确认的写调用时不给审批工具，免得模型抢先申请
            List<ToolCallback> offered = offered(toolCallbacks, context.scope());
            PromptAssembleRequest draft = new PromptAssembleRequest(
                history, offered, context.scope(), context.nodeId(), context.dependsOn(),
                context.skillManual(), context.node().getObjective(), userGoalOf(context),
                delegateCatalogOf(context, offered), context.frame().profileText(), platform,
                context.contract(), Strings.blankToNull(context.node().getTarget()), context.node().isTargetClaimed(),
                upstream
            );
            PromptBudget budget = promptAssembler.measure(draft);
            // 固定部分已经占满窗口时，历史只留最近一轮
            boolean exhausted = promptAssembler.exhausted(draft);
            int historyBudget = Objects.isNull(budget) ? Integer.MAX_VALUE : budget.history();
            // 同一轮内超窗口只重试一次，用局部变量控制，不递归
            boolean overflowRetried = false;
            ChatCompletionResponse response;
            while (true) {
                int keep = overflowRetried || exhausted
                    ? 1 : runtimeProperties.getReact().getHistoryKeepRounds();
                applyCompacted(history, historyCompactor.compact(
                    history, historyBudget, keep, context.scope().evidence(), context.scope().actions()));
                ChatCompletionRequest request = overflowRetried && Objects.nonNull(budget)
                    ? promptAssembler.assemble(draft, halved(budget.data()))
                    : promptAssembler.assemble(draft);
                if (!overflowRetried) {
                    Trace.at(TraceStage.REACT, "round")
                        .kv("round", round)
                        .kv("maxRounds", maxRounds)
                        .kv("historySize", history.size())
                        .kv("toolCount", offered.size())
                        .info();
                }
                try {
                    response = modelGateway.chat(ModelUse.REACT, context.frame().model(), request);
                    break;
                } catch (BusinessException ex) {
                    if (overflowRetried
                        || !Objects.equals(ex.getErrorCode(), RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW.code())) {
                        throw ex;
                    }
                    overflowRetried = true;
                    Trace.at(TraceStage.REACT, EVENT_OVERFLOW_RETRY).warn();
                }
            }
            context.scope().spend(tokensOf(response));
            ChatMessage assistant = OpenAiChatClientConverter.firstMessage(response);

            // 无 assistant：提醒并记停滞，超限则失败
            if (Objects.isNull(assistant)) {
                if (nudged(history, stall, maxStall)) {
                    return stalledFail(context, stall);
                }

                continue;
            }

            // 先写入带 tool_calls 的 assistant，再执行
            history.add(assistant);
            if (Strings.isNotBlank(assistant.getContent())) {
                appendNodeReply(context, assistant.getContent());
            }

            List<ChatToolCall> toolCalls = assistant.getToolCalls();
            if (Collections.isEmpty(toolCalls) && malformedCall(response)) {
                // 声称发起了工具调用却没有结构化调用：按调用格式错误提示，并计一次无进展
                malformedNudge(history, lastUnsuccessful);
                stall.recordStall();
                if (stall.exceeded(maxStall)) {
                    return stalledFail(context, stall);
                }
                continue;
            }

            // 有正文但无工具调用：同样提醒并记停滞
            if (Collections.isEmpty(toolCalls)) {
                if (nudged(history, stall, maxStall)) {
                    return stalledFail(context, stall);
                }

                continue;
            }

            // 逐个执行工具；按观察与控流状态决定继续、退出或停滞
            for (ChatToolCall toolCall : toolCalls) {
                ChatToolCallFunction function = toolCall.getFunction();
                String toolName = function.getName();
                String arguments = function.getArguments();
                Observation observation;
                int evidenceBefore = context.scope().evidence().size();
                ToolCallback toolCallback = ToolCallbacks.find(toolCallbacks, toolName);
                if (Objects.nonNull(toolCallback)) {
                    observation = toolInvoker.invoke(new ToolInvokeRequest(
                        toolContext, toolCallback, arguments
                    ));
                } else {
                    observation = Observation.rejected(
                        RuntimeErrorCode.CATALOG_DENIED,
                        ModelHint.CATALOG_DENIED.text("tool", toolName),
                        ModelHint.NEXT_CATALOG.text()
                    );
                    Trace.at(TraceStage.TOOL, "invoked")
                        .kv("tool", toolName)
                        .kv("outcome", observation.outcome())
                        .kv("errorCode", observation.errorCode())
                        .info();
                }

                // 业务与控流统一写 role=tool；没有产生证据的调用另记为节点动作，供跨轮重建
                history.add(ChatMessages.tool(toolCall.getId()).name(toolName).content(Objects.toString(observation.message(), "")).build());
                if (context.scope().evidence().size() == evidenceBefore) {
                    remember(context, toolCall, observation);
                }

                // 控流工具已让节点退出（完成/挂起/失败等）
                if (toolContext.hasExited()) {
                    skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_NODE_EXITED.text());
                    return exited(toolContext);
                }

                // finish 被拒（原因已在观测中）：记停滞，超限失败，否则打断本波工具改下一轮
                if (Objects.nonNull(toolContext.getFinishRejectedReason())) {
                    toolContext.clearFinishRejected();
                    skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_FINISH_REJECTED.text());
                    stall.recordStall();
                    if (stall.exceeded(maxStall)) {
                        return stalledFail(context, stall);
                    }

                    break;
                }

                // 按结论类型推进：非成功都打断本波改下一轮，其中停滞类记一次无进展；成功清零
                Outcome outcome = observation.outcome();
                lastUnsuccessful = outcome == Outcome.SUCCESS ? null : observation.message();
                // 越界写被拒：该写操作归其他节点，本节点已做完自己的业务调用时直接交接收口
                if (handOver(toolContext, toolName, observation)) {
                    skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_NODE_EXITED.text());
                    return exited(toolContext);
                }

                if (!outcome.advances()) {
                    skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_PREVIOUS_FAILED.text());
                    if (outcome.stalls()) {
                        String errorCode = Objects.isNull(observation.errorCode()) ? null : observation.errorCode().code();
                        stall.recordStall(toolLabel(context.contract(), toolName), errorCode);
                        if (stall.exceeded(maxStall)) {
                            return stalledFail(context, stall);
                        }
                    }

                    break;
                }

                stall.recordProgress();

                // 契约声明直接作答：以响应中的答复完成节点，不再回到模型；门槛未过则照常下一轮
                String reply = directReply(context, toolName, observation);
                if (Objects.nonNull(reply)) {
                    if (nodeFinisher.finish(toolContext, reply)) {
                        skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_NODE_EXITED.text());
                        return exited(toolContext);
                    }

                    toolContext.clearFinishRejected();
                }
            }
        }

        // 轮次用尽仍未由控流收口 → 失败，带上停在哪一步的说明
        Trace.at(TraceStage.REACT, "exited").kv("status", NodeStatus.FAILED).kv("reason", ExitReason.MAX_ROUNDS).error();
        return new ReActLoopResult(NodeStatus.FAILED, RuntimeMessage.NODE_ROUNDS_EXHAUSTED.text("step", titleOf(context.node())),
            null, null, RuntimeErrorCode.NODE_ROUNDS_EXHAUSTED.code());
    }

    /**
     * 用编辑后的新列表换掉循环里的历史。编辑器没有改入参；这里替换的是本循环自己的列表。
     *
     * @param history   循环内历史
     * @param compacted 编辑结果；未编辑或为空时不动
     */
    private static void applyCompacted(List<ChatMessage> history, @Nullable List<ChatMessage> compacted) {
        if (Objects.isNull(compacted) || compacted == history) {
            return;
        }
        history.clear();
        history.addAll(compacted);
    }

    /**
     * 数据预算减半，且不小于 0。
     *
     * @param dataBudget 原数据块预算
     * @return 减半后的预算
     */
    private static int halved(int dataBudget) {
        return Math.clamp(dataBudget / 2, 0, Math.max(dataBudget, 0));
    }

    /**
     * 把一次没有产生证据的调用记为节点动作：内置工具、执行前被拒或推迟的调用。
     *
     * <p>入参按契约脱敏后保存，续跑时与证据一起还原为"调用 → 返回"。
     * 观测带摘要时记摘要，不记结果正文。</p>
     *
     * @param context     循环上下文
     * @param call        模型的工具调用
     * @param observation 返回给模型的观测
     */
    private void remember(ReActLoopContext context, ChatToolCall call, Observation observation) {
        ChatToolCallFunction function = call.getFunction();
        String toolName = Objects.isNull(function) ? "tool" : function.getName();
        String raw = Objects.isNull(function) ? null : function.getArguments();
        stateFacade.act(context.scope(), remembered(
            context.scope().rounds(), call.getId(), toolName, argumentsOf(context, toolName, raw), observation
        ));
    }

    /**
     * 观测带摘要时，动作用摘要且标成摘要；否则记结果说明。
     *
     * @param round       所属轮次
     * @param callId      工具调用 id
     * @param toolName    工具名
     * @param arguments   脱敏后的入参
     * @param observation 观测
     * @return 节点动作
     */
    static NodeAction remembered(int round, String callId, String toolName, @Nullable String arguments,
                                 Observation observation) {
        String recap = observation.recap();
        if (Strings.isNotBlank(recap)) {
            return NodeAction.model(round, callId, toolName, arguments, recap, true);
        }
        return NodeAction.model(round, callId, toolName, arguments, observation.message());
    }

    /**
     * 直接作答文本：工具契约配置了 {@code returnDirect} 且业务成功时，取响应中该路径的文本。
     *
     * @param context     循环上下文
     * @param toolName    工具名
     * @param observation 本次观测
     * @return 答复文本；未配置、非成功或取不到非空文本为 {@code null}
     */
    private static @Nullable String directReply(ReActLoopContext context, String toolName, Observation observation) {
        SkillContract contract = context.contract();
        ToolSpec spec = Objects.isNull(contract) ? null : contract.tool(toolName);
        String path = Objects.isNull(spec) ? null : spec.getReturnDirect();
        JsonNode data = observation.data();
        if (Strings.isBlank(path) || observation.outcome() != Outcome.SUCCESS || Objects.isNull(data)) {
            return null;
        }

        JsonNode node = JSON.lookupNode(data, path);
        return JSON.hasValue(node) ? Strings.blankToNull(JSON.asString(node)) : null;
    }

    /**
     * 入参：按工具契约脱敏，不截短；不是合法 JSON 时原样保留。
     *
     * @param context  循环上下文
     * @param toolName 工具名
     * @param raw      模型给出的入参；可空
     * @return 脱敏后的完整入参；没有入参为 {@code null}
     */
    private static @Nullable String argumentsOf(ReActLoopContext context, String toolName, @Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }

        SkillContract contract = context.contract();
        ToolSpec spec = Objects.isNull(contract) ? null : contract.tool(toolName);
        try {
            return JSON.obj2str(ArgsBrief.masked(JSON.str2node(raw), spec));
        } catch (RuntimeException _) {
            return raw;
        }
    }

    /**
     * 给尚未写入 tool 消息的同波调用补一条，避免 assistant.tool_calls 缺对应 tool。
     *
     * @param history  对话历史
     * @param calls    本波 tool_calls
     * @param answered 已有 tool 消息的 call id
     * @param reason   未执行原因
     */
    private static void skipUnexecuted(List<ChatMessage> history, List<ChatToolCall> calls, Set<String> answered, String reason) {
        for (ChatToolCall call : calls) {
            if (answered.contains(call.getId())) {
                continue;
            }

            // 同波未执行的 call 也要补 tool 消息，否则下一轮 assistant.tool_calls 对不上
            ChatToolCallFunction function = call.getFunction();
            String name = Objects.nonNull(function) ? function.getName() : "tool";
            history.add(ChatMessages.tool(call.getId()).name(name).content(reason).build());
        }
    }

    /**
     * 模型声称发起了工具调用（结束原因为工具调用），却没有任何结构化调用。
     *
     * <p>典型情形：模型调用了本轮工具列表之外的工具，服务端没有把它解析成工具调用，而是写进了正文。</p>
     *
     * @param response 模型响应
     * @return 结束原因为工具调用时为 {@code true}
     */
    private static boolean malformedCall(ChatCompletionResponse response) {
        if (Collections.isEmpty(response.getChoices())) {
            return false;
        }

        return FINISH_TOOL_CALLS.equalsIgnoreCase(response.getChoices().getFirst().getFinishReason());
    }

    /**
     * 调用格式无效时的提醒：说明原因，并重申最近一次未成功调用的返回。
     *
     * @param history          对话历史
     * @param lastUnsuccessful 最近一次未成功调用返回给模型的说明；可空
     */
    private static void malformedNudge(List<ChatMessage> history, @Nullable String lastUnsuccessful) {
        Trace.at(TraceStage.REACT, "malformed_tool_call").info();
        String hint = ModelHint.MALFORMED_CALL.text();
        if (Strings.isNotBlank(lastUnsuccessful)) {
            hint = hint + ModelHint.MALFORMED_CALL_LAST.text("message", lastUnsuccessful);
        }

        history.add(ChatMessages.user(hint));
    }

    /**
     * 模型本轮没有发起工具调用：提醒改用工具并记一次停滞；若已超限返回 true。
     *
     * @param history  对话历史
     * @param stall    停滞跟踪
     * @param maxStall 最大无进展轮数
     * @return 超限则为 true
     */
    private static boolean nudged(List<ChatMessage> history, StallTracker stall, int maxStall) {
        Trace.at(TraceStage.REACT, "no_tool_calls").info();
        history.add(ChatMessages.user(ModelHint.NEXT_USE_TOOLS.text()));
        stall.recordStall();
        return stall.exceeded(maxStall);
    }

    /**
     * 越界写被拒后的交接收口：本节点已成功完成过业务调用时，以交接文案替模型 finish。
     *
     * <p>结束门槛仍由 {@link NodeFinisher} 判定；未通过时清掉拒绝原因，循环照常回给模型。</p>
     *
     * @param ctx         节点执行现场
     * @param toolName    被拒的写工具
     * @param observation 本次观测
     * @return 已收口为 {@code true}
     */
    private boolean handOver(ToolExecutionContext ctx, String toolName, Observation observation) {
        if (observation.errorCode() != RuntimeErrorCode.WRITE_OUT_OF_SCOPE
            || ctx.scope().evidence().stream().noneMatch(EvidenceHead::done)) {
            return false;
        }

        TaskNode node = ctx.getGraph().find(ctx.getNodeId());
        TaskNode owner = ctx.getGraph().targetOwner(toolName, ctx.getNodeId());
        String output = RuntimeMessage.NODE_HANDED_OVER.text(
            "step", titleOf(node), "owner", titleOf(owner)
        );
        if (nodeFinisher.finish(ctx, output)) {
            Trace.at(TraceStage.NODE, "handed_over").kv("tool", toolName)
                .kv("owner", Objects.isNull(owner) ? null : owner.getNodeId()).info();
            return true;
        }

        ctx.clearFinishRejected();
        return false;
    }

    /**
     * 节点在提示中的名称：标题，空则目标，再空则节点 ID。
     *
     * @param node 节点；可空
     * @return 名称；节点为空时为空串
     */
    private static String titleOf(@Nullable TaskNode node) {
        if (Objects.isNull(node)) {
            return "";
        }

        return Strings.defaultIfBlank(node.getTitle(), Strings.defaultIfBlank(node.getObjective(), node.getNodeId()));
    }

    /**
     * 连续无进展失败回执：带步骤名称，最后一次无进展是工具调用时再带上工具名称与错误码。
     *
     * @param context 循环上下文
     * @param stall   停滞跟踪
     * @return 失败结果
     */
    private static ReActLoopResult stalledFail(ReActLoopContext context, StallTracker stall) {
        Trace.at(TraceStage.REACT, "exited").kv("status", NodeStatus.FAILED).kv("reason", ExitReason.STALLED)
            .kv("lastTool", stall.lastTool()).kv("lastErrorCode", stall.lastErrorCode()).error();
        String message = RuntimeMessage.NODE_STALLED.text("step", titleOf(context.node()));
        String tool = stall.lastTool();
        if (Objects.nonNull(tool) && !tool.isBlank()) {
            message += RuntimeMessage.NODE_STALLED_LAST.text("tool", tool, "code", Objects.toString(stall.lastErrorCode(), "-"));
        }
        return new ReActLoopResult(NodeStatus.FAILED, message, null, null, RuntimeErrorCode.NODE_STALLED.code());
    }

    /**
     * 本次模型调用消耗的 token；响应未带用量时为 0。
     *
     * @param response 模型响应
     * @return token 数
     */
    private static long tokensOf(ChatCompletionResponse response) {
        ChatCompletionUsage usage = response.getUsage();
        return Objects.isNull(usage) || Objects.isNull(usage.getTotalTokens()) ? 0 : usage.getTotalTokens();
    }

    /**
     * 工具在提示中的名称：契约 label，缺省为注册名。
     *
     * @param contract 技能契约；可空
     * @param toolName 工具注册名
     * @return 工具名称
     */
    private static String toolLabel(@Nullable SkillContract contract, String toolName) {
        ToolSpec spec = Objects.isNull(contract) ? null : contract.getTools().get(toolName);
        return Objects.isNull(spec) ? toolName : Strings.defaultIfBlank(spec.getLabel(), toolName);
    }

    /**
     * 记一条本节点回复（带 round），供续跑时 history 按轮还原；空白跳过。
     *
     * @param context 循环上下文
     * @param text    回复正文或追问文案；可空
     */
    private static void appendNodeReply(ReActLoopContext context, @Nullable String text) {
        if (Strings.isBlank(text)) {
            return;
        }

        DialogueMessage message = new DialogueMessage(DialogueRole.AGENT, text);
        message.setNodeId(context.nodeId());
        message.setTaskId(context.taskId());
        message.setTraceId(context.frame().turn().traceId());
        message.setType(MessageType.AGENT_REPLY);
        message.setRound(context.scope().rounds());
        context.frame().turn().append(message);
    }

    /**
     * 按工具上下文上的节点态整理循环结果。
     *
     * @param ctx 工具执行上下文
     * @return 循环结果
     */
    private static ReActLoopResult exited(ToolExecutionContext ctx) {
        NodeStatus status = ctx.getNodeStatus();
        String message = switch (status) {
            case SUSPENDED -> ctx.getQuestion();
            case DONE, SKIPPED -> finishOutputText(ctx.getOutput());
            default -> ctx.getFailReason();
        };
        Trace.at(TraceStage.REACT, "exited")
            .kv("status", status)
            .kv("haltReason", ctx.getHaltReason())
            .kv("missing", ctx.getMissingParameters())
            .info();

        String errorCode = status == NodeStatus.FAILED ? RuntimeErrorCode.NODE_DECLARED_FAILED.code() : null;
        return new ReActLoopResult(
            status, message, ctx.getHaltReason(), ctx.getPendingAction(),
            status == NodeStatus.SUSPENDED ? ctx.getMissingParameters() : null,
            status == NodeStatus.SUSPENDED ? ctx.getSuggestions() : null,
            errorCode
        );
    }

    /**
     * 把 finish 输出转成节点完成文案；空或字面 {@code null} 丢弃。
     *
     * @param output finish 写出的产出；可空
     * @return 完成文案；空、空白或字面 {@code null} 则为 {@code null}
     */
    private static @Nullable String finishOutputText(@Nullable Object output) {
        if (Objects.isNull(output)) {
            return null;
        }

        String text = String.valueOf(output).trim();
        return Strings.isBlank(text) || "null".equals(text) ? null : text;
    }

    /**
     * 用户诉求：开任务时的用户原文，摘要会丢细节；续跑补参时追问回答另经历史传入，不替换总诉求。
     *
     * @param context 循环上下文
     * @return 诉求原文；可空
     */
    private static @Nullable String userGoalOf(ReActLoopContext context) {
        return context.frame().turn().task()
            .map(TaskMetadata::getRequest)
            .filter(Strings::isNotBlank)
            .orElseGet(() -> Strings.blankToNull(Strings.trim(context.frame().userInput())));
    }

    /**
     * 本轮提供给模型的工具：审批只在有被拦下待确认的写调用时提供。
     *
     * <p>只影响模型可见列表；执行仍按全量工具查找。写调用被拦下后同一轮其余调用都会跳过，申请确认须在下一轮发起。</p>
     *
     * @param tools 节点全部工具
     * @param scope 当前节点作用域
     * @return 本轮可见工具
     */
    private static List<ToolCallback> offered(List<ToolCallback> tools, NodeScope scope) {
        if (Objects.nonNull(scope.note(NodeNoteKey.GATED_WRITE))) {
            return tools;
        }

        return ToolCallbacks.without(tools, BuiltinToolAction.APPROVAL);
    }

    /**
     * 委派说明：本轮提供了委派工具才给出何时委派与可委派技能，否则不提委派。
     *
     * @param context 循环上下文
     * @param offered 本轮可见工具
     * @return 委派说明；不能委派为 {@code null}
     */
    private static @Nullable String delegateCatalogOf(ReActLoopContext context, List<ToolCallback> offered) {
        boolean delegable = ToolCallbacks.offers(offered, BuiltinToolAction.DELEGATE);
        if (!delegable || Collections.isEmpty(context.delegatableSkillKeys())) {
            return null;
        }

        return ModelHint.DELEGATE_CATALOG.text("skills", String.join(", ", context.delegatableSkillKeys()));
    }

    /**
     * 节点内循环未经控流工具收口、直接失败的原因。
     */
    private enum ExitReason {

        /**
         * 连续无进展超过上限
         */
        STALLED,

        /**
         * 轮次用尽
         */
        MAX_ROUNDS
    }
}
