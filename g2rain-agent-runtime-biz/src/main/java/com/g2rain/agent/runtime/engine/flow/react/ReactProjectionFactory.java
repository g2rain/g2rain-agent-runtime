package com.g2rain.agent.runtime.engine.flow.react;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.InputSpec;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.task.DelegateResult;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.support.ArgsBrief;
import com.g2rain.agent.runtime.support.RequestLocale;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 把节点现场收成结构化投影 record，供提示组装器序列化。
 *
 * <p>按固定优先级生成块，空块省略，是否计入预算由 {@link ReactProjection.BlockTag} 声明。
 * 单条超 {@link EvidenceView#itemLimit} 时：有可读证据的改为引用，其余改 {@link ReactProjection.OmittedValue}。
 * 循环在读出 {@code delegate_result} 后清掉节点便签，避免下一轮重复投影。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
@Component
public class ReactProjectionFactory {

    /**
     * 序列化投影值与反序列化委托结果。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 会话文件画面描述的摘录长度（字符），够区分是哪张图即可。
     */
    private static final int FILE_DESC_MAX_CHARS = 100;

    /**
     * 当前节点的执行提示。
     */
    private final PhaseHint phaseHint;

    /**
     * 投影长度阈值。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 依赖节点 outputs 的读取门面。
     */
    private final RuntimeStateFacade runtimeStateFacade;

    /**
     * 能力说明目录：取通用能力工具的用法。
     */
    private final CapabilityCatalog capabilityCatalog;

    /**
     * 单条是否超过 token 上限。
     */
    private final TokenMeter tokenMeter;

    /**
     * @param phaseHint          当前节点的执行提示
     * @param runtimeProperties  投影阈值
     * @param runtimeStateFacade 依赖 outputs
     * @param capabilityCatalog  能力说明目录
     * @param tokenMeter         token 估算
     */
    public ReactProjectionFactory(PhaseHint phaseHint, RuntimeProperties runtimeProperties,
                                  RuntimeStateFacade runtimeStateFacade, CapabilityCatalog capabilityCatalog,
                                  TokenMeter tokenMeter) {
        this.phaseHint = phaseHint;
        this.runtimeProperties = runtimeProperties;
        this.runtimeStateFacade = runtimeStateFacade;
        this.capabilityCatalog = capabilityCatalog;
        this.tokenMeter = tokenMeter;
    }

    /**
     * 按『数据在前、说明在后』生成投影块；计入预算的数据块之间的先后即超预算时的保留优先级（越靠前越优先保留）。没有内容的块直接省略。
     *
     * @param request 组装入参
     * @return 非空投影块
     */
    public List<ReactProjection.TaggedBlock> blocks(PromptAssembleRequest request) {
        List<ReactProjection.TaggedBlock> blocks = new ArrayList<>();
        add(blocks, ReactProjection.BlockTag.EVIDENCE_DIGEST, evidenceDigest(request));
        add(blocks, ReactProjection.BlockTag.UPSTREAM_EVIDENCE, upstreamEvidence(request));
        add(blocks, ReactProjection.BlockTag.DEPENDENCY_OUTPUTS, dependencyOutputs(request));
        add(blocks, ReactProjection.BlockTag.SHARED, shared(request));
        add(blocks, ReactProjection.BlockTag.PRIOR, prior(request));
        // 委派结果是一次性便签且体积很小，不计入预算，始终送达
        add(blocks, ReactProjection.BlockTag.DELEGATE_RESULT, delegateResult(request));
        add(blocks, ReactProjection.BlockTag.INPUT_SCHEMA, inputSchema(request));
        add(blocks, ReactProjection.BlockTag.OUTPUT_SCHEMA, outputSchema(request));
        add(blocks, ReactProjection.BlockTag.TOOL_CATALOG,
            ToolCatalogProjector.of(request.toolCallbacks(), request.contract()));
        add(blocks, ReactProjection.BlockTag.CAPABILITY_GUIDE, capabilityGuide(request));
        add(blocks, ReactProjection.BlockTag.TASK_PLAN, taskPlan(request));
        add(blocks, ReactProjection.BlockTag.NODE_GOAL, nodeGoal(request));
        return blocks;
    }

    /**
     * 空载荷或空列表不入投影，避免给模型空标签块。
     *
     * @param blocks  已收集的投影块
     * @param tag     块标签
     * @param payload 块内容；可空，空则跳过
     */
    private static void add(List<ReactProjection.TaggedBlock> blocks, ReactProjection.BlockTag tag,
                            @Nullable Object payload) {
        if (Objects.isNull(payload)) {
            return;
        }

        if (payload instanceof List<?> list && Collections.isEmpty(list)) {
            return;
        }

        blocks.add(new ReactProjection.TaggedBlock(tag, payload));
    }

    /**
     * 组装 {@code node_goal}：节点标识、目标、技能手册和平台上下文。
     *
     * @param request 组装入参
     * @return 节点目标投影
     */
    private ReactProjection.NodeGoalView nodeGoal(PromptAssembleRequest request) {
        SkillContract contract = request.contract();
        JsonNode platform = request.ambient();
        if (Objects.nonNull(platform) && platform.isEmpty()) {
            platform = null;
        }

        return new ReactProjection.NodeGoalView(
            request.nodeId(),
            Strings.blankToNull(request.objective()),
            Strings.blankToNull(request.userGoal()),
            RequestLocale.tag(),
            Strings.blankToNull(request.skillManual()),
            Objects.isNull(contract) ? null : contract.modeOrDefault(),
            request.targetClaimed() ? null : request.target(),
            phaseHint.hint(request.node(), contract, request.target(), request.targetClaimed()),
            Strings.blankToNull(request.delegateCatalog()),
            Strings.blankToNull(request.profileText()),
            platform
        );
    }

    /**
     * 组装 {@code input_schema}：契约声明字段与已绑定值。
     *
     * @param request 组装入参
     * @return 输入投影；声明与绑定都空时为 {@code null}
     */
    private ReactProjection.@Nullable InputSchemaView inputSchema(PromptAssembleRequest request) {
        List<ReactProjection.InputFieldView> declared = declaredInputs(request);
        List<ReactProjection.SourcedEntry> bound = sourcedEntries(request, request.node().inputs(), true);
        if (Collections.isEmpty(declared) && Collections.isEmpty(bound)) {
            return null;
        }

        return new ReactProjection.InputSchemaView(emptyToNull(declared), emptyToNull(bound));
    }

    /**
     * 把契约 inputs 转成字段视图，并带上当前绑定值。
     *
     * @param request 组装入参
     * @return 声明字段列表；无契约或无 inputs 时为空列表
     */
    private List<ReactProjection.InputFieldView> declaredInputs(PromptAssembleRequest request) {
        SkillContract contract = request.contract();
        if (Objects.isNull(contract) || contract.getInputs().isEmpty()) {
            return List.of();
        }

        return contract.getInputs().entrySet().stream()
            .map(entry -> inputField(request, entry.getKey(), entry.getValue(),
                request.node().inputs().get(entry.getKey())))
            .toList();
    }

    /**
     * 单个 input 字段：声明、绑定值和是否缺失。
     *
     * @param request 组装入参；取节点输入与单条上限
     * @param name    字段名
     * @param spec    契约声明
     * @param bound   当前绑定值；未绑定时可空
     * @return 字段投影
     */
    private ReactProjection.InputFieldView inputField(PromptAssembleRequest request, String name, InputSpec spec,
                                                      @Nullable Sourced<?> bound) {
        boolean missing = Objects.isNull(bound) && spec.isRequired();
        return new ReactProjection.InputFieldView(
            name,
            spec.isRequired(),
            Strings.blankToNull(spec.getFrom()),
            Strings.blankToNull(spec.getProvider()),
            Objects.isNull(bound) ? null : visible(request, bound, true),
            Objects.isNull(bound) ? null : bound.source().type(),
            missing ? Boolean.TRUE : null
        );
    }

    /**
     * 组装 {@code output_schema}：契约声明字段与已写出值。
     *
     * @param request 组装入参
     * @return 产出投影；声明与写出都空时为 {@code null}
     */
    private ReactProjection.@Nullable OutputSchemaView outputSchema(PromptAssembleRequest request) {
        List<ReactProjection.OutputFieldView> declared = declaredOutputs(request.contract());
        List<ReactProjection.SourcedEntry> written = sourcedEntries(request, request.node().outputs(), true);
        if (Collections.isEmpty(declared) && Collections.isEmpty(written)) {
            return null;
        }

        return new ReactProjection.OutputSchemaView(emptyToNull(declared), emptyToNull(written));
    }

    /**
     * 把契约 outputs 转成字段视图。
     *
     * @param contract 技能契约；可空
     * @return 声明字段列表；无契约或无 outputs 时为空列表
     */
    private static List<ReactProjection.OutputFieldView> declaredOutputs(@Nullable SkillContract contract) {
        if (Objects.isNull(contract) || contract.getOutputs().isEmpty()) {
            return List.of();
        }

        return contract.getOutputs().entrySet().stream()
            .map(entry -> outputField(entry.getKey(), entry.getValue()))
            .toList();
    }

    /**
     * 单个 output 字段声明。
     *
     * @param name 字段名
     * @param spec 契约声明
     * @return 字段投影
     */
    private static ReactProjection.OutputFieldView outputField(String name, OutputSpec spec) {
        return new ReactProjection.OutputFieldView(
            name,
            spec.typeOrDefault(),
            spec.isRequired(),
            Collections.isEmpty(spec.getFields()) ? null : spec.getFields(),
            Objects.isNull(spec.getMinItems()) ? null : spec.minItemsOrDefault(),
            Strings.blankToNull(spec.getHint()),
            spec.getShare(),
            Objects.isNull(spec.getEntity()) ? null : Strings.blankToNull(spec.getEntity().getType())
        );
    }

    /**
     * 组装 {@code evidence_digest}：本节点证据头摘要。
     *
     * @param request 组装入参
     * @return 证据列表；无证据时为 {@code null}
     */
    private @Nullable List<ReactProjection.EvidenceItemView> evidenceDigest(PromptAssembleRequest request) {
        if (Collections.isEmpty(request.node().evidence())) {
            return null;
        }

        return request.node().evidence().stream().map(ReactProjectionFactory::evidenceItem).toList();
    }

    /**
     * 组装 {@code capability_guide}：本节点可用的通用能力工具及其用法；没有用法的能力不出现。
     *
     * @param request 组装入参
     * @return 能力用法列表；没有时为空列表
     */
    private List<ReactProjection.CapabilityGuideView> capabilityGuide(PromptAssembleRequest request) {
        List<ReactProjection.CapabilityGuideView> guides = new ArrayList<>();
        for (ToolCallback callback : request.toolCallbacks()) {
            String toolName = callback.getToolDefinition().name();
            CapabilitySpec spec = capabilityCatalog.spec(toolName);
            if (Objects.nonNull(spec) && Strings.isNotBlank(spec.guide())) {
                guides.add(new ReactProjection.CapabilityGuideView(toolName, spec.guide().trim()));
            }
        }

        return guides;
    }

    /**
     * 组装 {@code upstream_evidence}：上游节点查询结果；不超限给全文，超限改为引用。
     *
     * @param request 组装入参
     * @return 上游结果列表；没有时为 {@code null}
     */
    private @Nullable List<ReactProjection.UpstreamEvidenceView> upstreamEvidence(PromptAssembleRequest request) {
        if (Collections.isEmpty(request.upstream())) {
            return null;
        }

        int limit = itemLimit(request);
        RuntimeProperties.React react = runtimeProperties.getReact();
        return request.upstream().stream()
            .map(item -> new ReactProjection.UpstreamEvidenceView(item.nodeId(), item.evidenceId(), item.tool(),
                item.key(), item.path(), upstreamValue(item, limit, react)))
            .toList();
    }

    /**
     * 上游证据单条：未超限给全文，超限用 {@link EvidenceView#bounded} 改为引用。
     *
     * @param item  上游抽取项
     * @param limit 单条 token 上限
     * @param react 引用结构配置
     * @return JSON 节点
     */
    private JsonNode upstreamValue(EvidenceReader.EvidenceExtract item, int limit, RuntimeProperties.React react) {
        JsonNode node = item.value();
        if (node.isNull()) {
            return JsonNodeFactory.instance.objectNode();
        }

        return EvidenceView.bounded(item.evidenceId(), item.path(), node, limit, react, tokenMeter);
    }

    /**
     * 单条证据头转投影项。
     *
     * @param head 证据头
     * @return 证据投影
     */
    private static ReactProjection.EvidenceItemView evidenceItem(EvidenceHead head) {
        List<ReactProjection.ExtractCountView> counts = List.of();
        if (Objects.nonNull(head.extractCounts()) && !head.extractCounts().isEmpty()) {
            counts = head.extractCounts().entrySet().stream()
                .map(entry -> new ReactProjection.ExtractCountView(entry.getKey(), entry.getValue()))
                .toList();
        }

        return new ReactProjection.EvidenceItemView(
            head.evidenceId(),
            head.toolName(),
            head.status(),
            head.businessOk(),
            head.empty(),
            emptyToNull(counts),
            head.failureKind(),
            Strings.blankToNull(head.argsBrief()),
            Strings.blankToNull(head.resultBrief())
        );
    }

    /**
     * 组装 {@code dependency_outputs}：依赖节点已写出的值。
     *
     * @param request 组装入参
     * @return 依赖产出列表；无依赖或全空时为 {@code null}
     */
    private @Nullable List<ReactProjection.SourcedEntry> dependencyOutputs(PromptAssembleRequest request) {
        if (Collections.isEmpty(request.dependsOn())) {
            return null;
        }

        return emptyToNull(sourcedEntries(request,
            runtimeStateFacade.outputsOf(request.node().turn(), request.dependsOn()), true));
    }

    /**
     * 组装 {@code shared}：任务记忆与会话记忆中的共享值。
     *
     * @param request 组装入参
     * @return 共享值投影；两边都空时为 {@code null}
     */
    private ReactProjection.@Nullable SharedView shared(PromptAssembleRequest request) {
        // 共享值超限一律 OmittedValue：来源证据可能不在本节点可读范围
        List<ReactProjection.SourcedEntry> task = sourcedEntries(request, request.node().turn().shared(), false);
        List<ReactProjection.SourcedEntry> session = sourcedEntries(request, request.node().turn().sessionShared(),
            false);
        if (Collections.isEmpty(task) && Collections.isEmpty(session)) {
            return null;
        }

        return new ReactProjection.SharedView(emptyToNull(task), emptyToNull(session));
    }

    /**
     * 组装 {@code prior}：开任务时写入的任务前情切片，加上本会话出现过的图片和视频。
     *
     * @param request 组装入参
     * @return 任务前情投影；全空时为 {@code null}
     */
    private ReactProjection.@Nullable PriorView prior(PromptAssembleRequest request) {
        TurnScope turn = request.node().turn();
        List<ReactProjection.ConversationFileView> files = conversationFiles(turn);
        Prior prior = turn.prior().orElse(null);
        if (Objects.isNull(prior)) {
            return files.isEmpty() ? null : new ReactProjection.PriorView(null, null, files);
        }

        List<ReactProjection.PriorTaskView> tasks = prior.tasks().stream()
            .map(record -> new ReactProjection.PriorTaskView(
                record.taskId(), Strings.blankToNull(record.goal()), record.status(), Strings.blankToNull(record.summary()),
                Strings.blankToNull(record.request()),
                Optional.ofNullable(record.rejected())
                    .map(rejected -> new ReactProjection.RejectedView(rejected.toolName(), rejected.args()))
                    .orElse(null),
                ReactProjection.FileView.listOf(record.attachments())
            ))
            .toList();
        List<ReactProjection.PriorEntityView> entities = prior.entities().entrySet().stream()
            .map(entry -> new ReactProjection.PriorEntityView(
                entry.getKey(), entry.getValue().displayName(), Strings.blankToNull(entry.getValue().taskId())
            ))
            .toList();
        if (Collections.isEmpty(tasks) && Collections.isEmpty(entities) && files.isEmpty()) {
            return null;
        }

        return new ReactProjection.PriorView(emptyToNull(tasks), emptyToNull(entities), emptyToNull(files));
    }

    /**
     * 本会话消息上带 fileId 的图片和视频，按 fileId 去重，只留最近的若干个。
     *
     * <p>与能力工具校验「文件属于本会话」用同一份对话，列出的文件都能作为参考图使用。</p>
     *
     * @param turn 本轮视图
     * @return 会话文件，按出现先后排列；没有时为空列表
     */
    private List<ReactProjection.ConversationFileView> conversationFiles(TurnScope turn) {
        Map<Long, ReactProjection.ConversationFileView> byId = new LinkedHashMap<>();
        for (DialogueMessage message : turn.allDialogue()) {
            DialogueRole role = message.getRole();
            if ((role != DialogueRole.USER && role != DialogueRole.AGENT)
                || Collections.isEmpty(message.getAttachments())) {
                continue;
            }
            for (Attachment attachment : message.getAttachments()) {
                Long fileId = attachment.fileId();
                boolean media = attachment.type() == AttachmentType.IMAGE || attachment.type() == AttachmentType.VIDEO;
                // 生成中的还没有 fileId，不能引用
                if (!media || Objects.isNull(fileId)) {
                    continue;
                }
                // 再次出现的按最近一次排位
                byId.remove(fileId);
                byId.put(fileId, new ReactProjection.ConversationFileView(fileId, attachment.type().name(),
                    Objects.toString(attachment.title(), ""), role.name(),
                    Strings.blankToNull(RuntimeUtils.clip(attachment.content(), FILE_DESC_MAX_CHARS))));
            }
        }
        List<ReactProjection.ConversationFileView> files = List.copyOf(byId.values());
        int max = Math.max(0, runtimeProperties.getState().getPriorFilesMax());
        return files.size() > max ? files.subList(files.size() - max, files.size()) : files;
    }

    /**
     * 组装 {@code task_plan}：任务内全部步骤与状态，让节点知道其他部分由谁完成；单步骤任务省略。
     *
     * @param request 组装入参
     * @return 计划视图；不足两个步骤时为 {@code null}
     */
    private static @Nullable List<ReactProjection.PlanStepView> taskPlan(PromptAssembleRequest request) {
        List<TaskNode> nodes = request.node().turn().graph().getNodes();
        if (nodes.size() < 2) {
            return null;
        }

        return nodes.stream()
            .map(node -> new ReactProjection.PlanStepView(node.getTitle(), node.getStatus(),
                Objects.equals(node.getNodeId(), request.nodeId()) ? Boolean.TRUE : null))
            .toList();
    }

    /**
     * 组装 {@code delegate_result}。只读便签，清除放在循环确认提示之后。
     *
     * @param request 组装入参
     * @return 委派结果投影；无便签时为 {@code null}
     */
    private ReactProjection.@Nullable DelegateResultView delegateResult(PromptAssembleRequest request) {
        // 投影只读便签：循环确认块进入提示后再清
        DelegateResult result = request.node().note(NodeNote.DELEGATE_RESULT);
        if (Objects.isNull(result)) {
            return null;
        }

        return new ReactProjection.DelegateResultView(
            Strings.blankToNull(result.skillKey()),
            result.status().name(),
            Strings.blankToNull(result.errorCode()),
            clipText(result.errorMessage())
        );
    }

    /**
     * 委派错误文案按观测错误上限截断。
     *
     * @param text 原文；可空
     * @return 截断后的文本；空白输入为 {@code null}
     */
    private @Nullable String clipText(@Nullable String text) {
        if (Strings.isBlank(text)) {
            return null;
        }
        return RuntimeUtils.clip(text.trim(), runtimeProperties.getReact().getObservationErrorMaxChars());
    }

    /**
     * 把 sourced 值表转成投影条目。
     *
     * @param request          组装入参；取单条上限
     * @param values           路径到 sourced 值
     * @param evidenceAsRef    超限且来源为证据时是否改为引用
     * @return 投影条目列表；输入为空时为空列表
     */
    private List<ReactProjection.SourcedEntry> sourcedEntries(PromptAssembleRequest request,
                                                              Map<String, Sourced<?>> values,
                                                              boolean evidenceAsRef) {
        return values.entrySet().stream()
            .map(entry -> new ReactProjection.SourcedEntry(
                entry.getKey(),
                visible(request, entry.getValue(), evidenceAsRef),
                entry.getValue().source().type(),
                Strings.blankToNull(entry.getValue().source().ref())
            ))
            .toList();
    }

    /**
     * 带源值给模型看的内容：敏感值显示为 {@link ArgsBrief#MASK}；不超限给全文；
     * 超限且来源为证据、允许引用时改为引用，否则改 {@link ReactProjection.OmittedValue}。
     *
     * @param request       组装入参
     * @param sourced       带源值
     * @param evidenceAsRef 超限且来源为证据时是否改为引用
     * @return JSON 节点
     */
    private JsonNode visible(PromptAssembleRequest request, Sourced<?> sourced, boolean evidenceAsRef) {
        if (sourced.sensitive()) {
            return JsonNodeFactory.instance.stringNode(ArgsBrief.MASK);
        }
        JsonNode node = JSON.obj2node(sourced.value());
        if (node.isNull()) {
            return JsonNodeFactory.instance.objectNode();
        }

        int limit = itemLimit(request);
        if (tokenMeter.count(node) <= limit) {
            return node;
        }
        // 有可读证据时换成引用；共享值等不允许时改占位
        if (evidenceAsRef && sourced.source().type() == SourceType.EVIDENCE) {
            return EvidenceView.of(sourced.source().ref(), sourced.source().path(), node,
                runtimeProperties.getReact());
        }
        Integer items = node.isArray() ? node.size() : null;
        Integer fields = node.isObject() ? node.size() : null;
        return JSON.obj2node(new ReactProjection.OmittedValue(true, JSON.obj2str(node).length(), items, fields));
    }

    /**
     * 本轮单条内容给模型的 token 上限。
     *
     * @param request 组装入参
     * @return token 上限
     */
    private int itemLimit(PromptAssembleRequest request) {
        return EvidenceView.itemLimit(request.node().turn(), request.model(), runtimeProperties);
    }

    /**
     * 空列表投影为 {@code null}，配合 {@code NON_NULL} 省略字段。
     *
     * @param values 原列表
     * @return 非空列表原样返回；空列表为 {@code null}
     */
    private static <T> @Nullable List<T> emptyToNull(List<T> values) {
        return Collections.isEmpty(values) ? null : values;
    }
}
