package com.g2rain.agent.runtime.engine.flow.react;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.domain.react.ReActLoopContext;
import com.g2rain.agent.runtime.domain.react.ReActLoopResult;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.progress.StepStage;
import com.g2rain.agent.runtime.domain.state.task.DelegateResult;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.Outcome;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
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
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.enums.ModelCapability;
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
     * token 估算：把已组装的消息和工具定义计成输入 token，交给模型网关。
     */
    private final TokenMeter tokenMeter;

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
            RoundStep step = oneRound(context, round, maxRounds, maxStall, history, toolCallbacks, toolContext,
                platform, upstream, stall, lastUnsuccessful);
            if (Objects.nonNull(step.done())) {
                return step.done();
            }
            lastUnsuccessful = step.lastUnsuccessful();
        }

        // 轮次用尽仍未由控流收口 → 失败，带上停在哪一步的说明
        Trace.at(TraceStage.REACT, "exited").kv("status", NodeStatus.FAILED).kv("reason", ExitReason.MAX_ROUNDS).error();
        return new ReActLoopResult(NodeStatus.FAILED, RuntimeMessage.NODE_ROUNDS_EXHAUSTED.text("step", titleOf(context.node())),
            null, null, RuntimeErrorCode.NODE_ROUNDS_EXHAUSTED.code());
    }

    /**
     * 跑一轮：刷新进展、组提示、调模型，再按模型回复决定停滞、下一轮或执行工具。
     *
     * @param context          循环上下文
     * @param round            本轮下标，从 0 起，只写轨迹
     * @param maxRounds        最大轮次
     * @param maxStall         最大无进展轮数
     * @param history          节点历史
     * @param toolCallbacks    节点全部工具
     * @param toolContext      工具执行现场
     * @param platform         平台上下文
     * @param upstream         上游查询结果
     * @param stall            停滞跟踪
     * @param lastUnsuccessful 最近一次未成功调用的说明；可空
     * @return 本轮去向
     */
    private RoundStep oneRound(ReActLoopContext context, int round, int maxRounds, int maxStall,
                               List<ChatMessage> history, List<ToolCallback> toolCallbacks,
                               ToolExecutionContext toolContext, JsonNode platform,
                               List<EvidenceReader.EvidenceExtract> upstream, StallTracker stall,
                               @Nullable String lastUnsuccessful) {
        // 轮次按节点累计（跨轮续跑接着数），与消息、工具调用记录同一计数；下一轮开始时上一轮自动完成
        context.scope().round();
        int nodeRound = context.scope().rounds();
        stepEvents.start(StepStage.ROUND, RuntimeMessage.STEP_ROUND.text("n", String.valueOf(nodeRound)),
            context.nodeId(), nodeRound);
        // 调模型前先刷热态，崩溃后能按当前轮次恢复
        stateFacade.flush(context.frame().turn());

        // 本轮可见工具：没有被拦下待确认的写调用时不给审批工具，免得模型抢先申请
        List<ToolCallback> offered = offered(toolCallbacks, context.scope());
        PromptAssembleRequest draft = assembleDraft(context, history, offered, platform, upstream);
        PromptAssembler.Round prepared = promptAssembler.prepare(draft);
        // 固定部分已经占满窗口时，历史只留最近一轮
        boolean exhausted = prepared.exhausted();
        ChatCompletionResponse response = callModel(context, round, maxRounds, history, offered, draft, exhausted);
        context.scope().spend(tokensOf(response));
        ChatMessage assistant = OpenAiChatClientConverter.firstMessage(response);

        // 无 assistant：提醒并记停滞，超限则失败
        if (Objects.isNull(assistant)) {
            if (nudged(history, stall, maxStall)) {
                return RoundStep.done(stalledFail(context, stall));
            }
            return RoundStep.next(lastUnsuccessful);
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
                return RoundStep.done(stalledFail(context, stall));
            }
            return RoundStep.next(lastUnsuccessful);
        }

        // 有正文但无工具调用：同样提醒并记停滞
        if (Collections.isEmpty(toolCalls)) {
            if (nudged(history, stall, maxStall)) {
                return RoundStep.done(stalledFail(context, stall));
            }
            return RoundStep.next(lastUnsuccessful);
        }

        // 逐个执行工具；按观察与控流状态决定继续、退出或停滞
        return executeCalls(context, history, toolCalls, toolCallbacks, toolContext, stall, maxStall, lastUnsuccessful);
    }

    /**
     * 组装本轮提示词入参（含当前容量）。
     */
    private PromptAssembleRequest assembleDraft(ReActLoopContext context, List<ChatMessage> history,
                                                List<ToolCallback> offered, @Nullable JsonNode platform,
                                                List<EvidenceReader.EvidenceExtract> upstream) {
        return new PromptAssembleRequest(
            history, offered, context.scope(), context.nodeId(), context.dependsOn(),
            context.skillManual(), context.node().getObjective(), userGoalOf(context),
            delegateCatalogOf(context, offered), context.frame().profileText(), platform,
            context.contract(), Strings.blankToNull(context.node().getTarget()), context.node().isTargetClaimed(),
            upstream, context.frame().turn().capacityFor(context.frame().model()), context.frame().model()
        );
    }

    /**
     * 压缩历史、组装提示并调用模型。上下文过长时按更新后的容量重算预算，历史只留 1 轮、数据预算减半后重试。
     *
     * @param context   循环上下文
     * @param round     本轮下标，从 0 起
     * @param maxRounds 最大轮次
     * @param history   节点历史
     * @param offered   本轮可见工具
     * @param draft     组装入参（容量在每次尝试时重取）
     * @param exhausted 固定部分是否已经占满窗口
     * @return 模型响应
     */
    private ChatCompletionResponse callModel(ReActLoopContext context, int round, int maxRounds,
                                             List<ChatMessage> history, List<ToolCallback> offered,
                                             PromptAssembleRequest draft, boolean exhausted) {
        int overflowRetries = Math.max(0, runtimeProperties.getModel().getOverflowRetries());
        for (int attempt = 0; ; attempt++) {
            boolean overflowRetry = attempt > 0;
            PromptAssembleRequest attemptDraft = overflowRetry
                ? assembleDraft(context, history, offered, draft.ambient(), draft.upstream())
                : draft;
            PromptAssembler.Round prepared = promptAssembler.prepare(attemptDraft);
            PromptBudget budget = prepared.budget();
            boolean attemptExhausted = exhausted || prepared.exhausted();
            int keep = overflowRetry || attemptExhausted
                ? 1 : runtimeProperties.getReact().getHistoryKeepRounds();
            applyCompacted(history, historyCompactor.compact(
                history, budget.history(), keep, context.scope().evidence(), context.scope().actions()));
            ChatCompletionRequest request = overflowRetry
                ? prepared.assemble(halved(budget.data()))
                : prepared.assemble();
            // 委派结果已写入本轮准备结果；清便签后超窗口重试仍复用这份提示
            clearDelegateResult(context.scope());
            if (!overflowRetry) {
                Trace.at(TraceStage.REACT, "round")
                    .kv("round", round)
                    .kv("maxRounds", maxRounds)
                    .kv("historySize", history.size())
                    .kv("toolCount", offered.size())
                    .info();
            }
            try {
                return chat(context, request);
            } catch (BusinessException ex) {
                BusinessException failure = ex;
                // 对话模型不支持内容块：本轮改形态 B，去掉内容块再发一次（不占用超长重试）
                if (Objects.equals(failure.getErrorCode(), RuntimeErrorCode.MODEL_INPUT_UNSUPPORTED.code())
                    && !context.frame().turn().mediaFormB()) {
                    context.frame().turn().markMediaFormB();
                    stripMediaParts(request);
                    try {
                        return chat(context, request);
                    } catch (BusinessException retried) {
                        failure = retried;
                    }
                }
                // 非超长错误，或已用尽超长重试次数：直接抛出
                if (!Objects.equals(failure.getErrorCode(), RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW.code())
                    || attempt >= overflowRetries) {
                    throw failure;
                }
                Trace.at(TraceStage.REACT, EVENT_OVERFLOW_RETRY).warn();
            }
        }
    }

    /**
     * 按模型给出的工具调用逐个执行。打断本波时进入下一轮，控流收口时结束循环。
     *
     * @param context          循环上下文
     * @param history          节点历史
     * @param toolCalls        本波工具调用
     * @param toolCallbacks    节点全部工具
     * @param toolContext      工具执行现场
     * @param stall            停滞跟踪
     * @param maxStall         最大无进展轮数
     * @param lastUnsuccessful 进入本波前的未成功说明；可空
     * @return 本轮去向
     */
    private RoundStep executeCalls(ReActLoopContext context, List<ChatMessage> history, List<ChatToolCall> toolCalls,
                                   List<ToolCallback> toolCallbacks, ToolExecutionContext toolContext,
                                   StallTracker stall, int maxStall, @Nullable String lastUnsuccessful) {
        String unsuccessful = lastUnsuccessful;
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
                return RoundStep.done(exited(toolContext));
            }

            // finish 被拒（原因已在观测中）：记停滞，超限失败，否则打断本波工具改下一轮
            if (Objects.nonNull(toolContext.getFinishRejectedReason())) {
                toolContext.clearFinishRejected();
                skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_FINISH_REJECTED.text());
                stall.recordStall();
                if (stall.exceeded(maxStall)) {
                    return RoundStep.done(stalledFail(context, stall));
                }
                return RoundStep.next(unsuccessful);
            }

            // 按结论类型推进：非成功都打断本波改下一轮，其中停滞类记一次无进展；成功清零
            Outcome outcome = observation.outcome();
            unsuccessful = outcome == Outcome.SUCCESS ? null : observation.message();
            // 越界写被拒：该写操作归其他节点，本节点已做完自己的业务调用时直接交接收口
            if (handOver(toolContext, toolName, observation)) {
                skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_NODE_EXITED.text());
                return RoundStep.done(exited(toolContext));
            }

            if (!outcome.advances()) {
                skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_PREVIOUS_FAILED.text());
                if (outcome.stalls()) {
                    stall.recordStall(toolLabel(context.contract(), toolName), observation.code());
                    if (stall.exceeded(maxStall)) {
                        return RoundStep.done(stalledFail(context, stall));
                    }
                }
                return RoundStep.next(unsuccessful);
            }

            stall.recordProgress();

            // 契约声明直接作答：以响应中的答复完成节点，不再回到模型；门槛未过则照常下一轮
            String reply = directReply(context, toolName, observation);
            if (Objects.nonNull(reply)) {
                if (nodeFinisher.finish(toolContext, reply)) {
                    skipUnexecuted(history, toolCalls, Set.of(toolCall.getId()), ModelHint.SKIP_NODE_EXITED.text());
                    return RoundStep.done(exited(toolContext));
                }
                toolContext.clearFinishRejected();
            }
        }
        return RoundStep.next(unsuccessful);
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
     * 去掉请求里全部消息的媒体内容块，形态 B 重发时只留文本。
     *
     * @param request 刚被拒绝的聊天请求
     */
    private static void stripMediaParts(ChatCompletionRequest request) {
        List<ChatMessage> messages = request.getMessages();
        if (Collections.isEmpty(messages)) {
            return;
        }
        for (ChatMessage message : messages) {
            // 文本留在 content，内容块清空后序列化回纯字符串
            message.setParts(null);
        }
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
     * 发一次 ReAct 模型请求。未指定模型且带原图/原视频时声明能力，由模型服务选能看的模型；
     * 已降为形态 B 时不再声明。
     *
     * @param context 循环上下文
     * @param request 已组装的请求
     * @return 模型响应
     */
    private ChatCompletionResponse chat(ReActLoopContext context, ChatCompletionRequest request) {
        List<ModelCapability> require =
            TurnMediaSupport.requiredCapabilities(context.frame().turn(), context.frame().model());
        return modelGateway.chat(ModelUse.REACT, context.frame().model(), request, estimatedInput(request), require);
    }

    /**
     * 已组装请求的估算输入 token：消息的正文与工具参数，加上工具定义。
     *
     * @param request 发给模型的请求
     * @return 带余量的估算输入 token
     */
    private int estimatedInput(ChatCompletionRequest request) {
        int tokens = tokenMeter.count(request.getMessages());
        // 工具定义按紧凑 JSON 计；未声明工具时不加
        if (Collections.isNotEmpty(request.getTools())) {
            tokens += tokenMeter.count(JSON.obj2str(request.getTools()));
        }
        return tokens;
    }

    /**
     * 委派结果已进入本轮提示后清掉一次性便签，避免下一轮重复投影。
     *
     * @param scope 当前节点作用域
     */
    private static void clearDelegateResult(NodeScope scope) {
        DelegateResult result = scope.note(NodeNote.DELEGATE_RESULT);
        if (Objects.isNull(result)) {
            return;
        }
        scope.note(NodeNote.DELEGATE_RESULT, null);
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
        stateFacade.act(context.scope(), remembered(
            context.scope().rounds(), call.getId(), function.getName(),
            argumentsOf(context, function.getName(), function.getArguments()), observation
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
            return JSON.obj2str(ArgsBrief.masked(JSON.parse(raw), spec));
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
            history.add(ChatMessages.tool(call.getId()).name(call.getFunction().getName()).content(reason).build());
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

        DialogueMessage message = DialogueMessage.agentReply(text, context.frame().turn().traceId());
        message.setNodeId(context.nodeId());
        message.setTaskId(context.taskId());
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
     * 把 finish 输出转成节点完成文案；空或空白丢弃。
     *
     * @param output finish 写出的产出文案；可空
     * @return 完成文案；空或空白则为 {@code null}
     */
    private static @Nullable String finishOutputText(@Nullable String output) {
        return Strings.blankToNull(Strings.trim(output));
    }

    /**
     * 用户诉求：开任务时的用户原文，摘要会丢细节；续跑补参时追问回答另经历史传入，不替换总诉求。
     * 诉求原文后会附上本轮图片和视频附件行（含文件 ID）。
     *
     * @param context 循环上下文
     * @return 诉求原文；可空
     */
    private static @Nullable String userGoalOf(ReActLoopContext context) {
        return context.frame().turn().task()
            .map(TaskMetadata::getRequest)
            .filter(Strings::isNotBlank)
            .map(request -> context.frame().turn().userInputWithAttachments(request))
            .orElseGet(() -> Strings.blankToNull(Strings.trim(context.frame().userInputWithAttachments())));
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
        if (Objects.nonNull(scope.note(NodeNote.GATED_WRITE))) {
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
        List<Skill> skills = context.delegatableSkills();
        if (!delegable || Collections.isEmpty(skills)) {
            return null;
        }

        List<String> lines = skills.stream()
            .map(skill -> ModelHint.DELEGATE_SKILL.text(
                "key", skill.skillKey(),
                "desc", Strings.defaultIfBlank(skill.semanticDesc(), Strings.defaultIfBlank(skill.skillName(), ""))))
            .toList();
        return ModelHint.DELEGATE_CATALOG.text("skills", String.join("\n", lines));
    }

    /**
     * 一轮的去向：已经收口则带结果，否则带上留给下一轮的未成功说明。
     *
     * @param done             本轮结果；继续下一轮时为 {@code null}
     * @param lastUnsuccessful 最近一次未成功调用返回给模型的说明；可空
     * @author alpha
     * @since 2026/12/10
     */
    private record RoundStep(@Nullable ReActLoopResult done, @Nullable String lastUnsuccessful) {

        /**
         * 本轮已经收口。
         *
         * @param result 循环结果
         * @return 带结果的去向
         */
        private static RoundStep done(ReActLoopResult result) {
            return new RoundStep(result, null);
        }

        /**
         * 进入下一轮。
         *
         * @param lastUnsuccessful 留给下一轮的未成功说明；可空
         * @return 继续循环的去向
         */
        private static RoundStep next(@Nullable String lastUnsuccessful) {
            return new RoundStep(null, lastUnsuccessful);
        }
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
