package com.g2rain.agent.runtime.engine.flow.react;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.InputSpec;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeNoteKey;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.task.DelegateResult;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.support.ArgsBrief;
import com.g2rain.agent.runtime.support.JsonClip;
import com.g2rain.agent.runtime.support.RequestLocale;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 把节点现场收成结构化投影 record，供提示组装器序列化。
 *
 * <p>按固定优先级生成块，空块省略，并标明是否计入数据预算。超长值替换为 {@link ReactProjection.OmittedValue}。
 * {@code delegate_result} 读出后会从节点便签清掉，避免下一轮重复投影。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
@Slf4j
@Component
public class ReactProjectionFactory {

    /**
     * 序列化投影值与反序列化委托结果。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 委派结果块标签；组装方据此确认块已送达后再清一次性便签。
     */
    public static final String DELEGATE_RESULT_TAG = "delegate_result";

    /**
     * 前情块标签。
     */
    public static final String PRIOR_TAG = "prior";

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
     * 上游证据单条是否超过 token 上限。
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
     * 按固定优先级生成投影块；没有内容的块直接省略。
     *
     * @param request 组装入参
     * @return 非空投影块
     */
    public List<ReactProjection.TaggedBlock> blocks(PromptAssembleRequest request) {
        List<ReactProjection.TaggedBlock> blocks = new ArrayList<>();
        add(blocks, "node_goal", nodeGoal(request), false);
        add(blocks, "task_plan", taskPlan(request), false);
        // 委派结果是一次性便签且体积很小，不计入预算，始终送达
        add(blocks, DELEGATE_RESULT_TAG, delegateResult(request), false);
        add(blocks, "input_schema", inputSchema(request), false);
        add(blocks, "tool_catalog", ToolCatalogProjector.of(request.toolCallbacks(), request.contract()), false);
        add(blocks, "capability_guide", capabilityGuide(request), false);
        add(blocks, "evidence_digest", evidenceDigest(request), true);
        add(blocks, "upstream_evidence", upstreamEvidence(request), true);
        add(blocks, "output_schema", outputSchema(request), false);
        add(blocks, "dependency_outputs", dependencyOutputs(request), true);
        add(blocks, "shared", shared(request), true);
        add(blocks, PRIOR_TAG, prior(request), true);
        return blocks;
    }

    /**
     * 空载荷或空列表不入投影，避免给模型空标签块。
     *
     * @param blocks   已收集的投影块
     * @param tag      标签名
     * @param payload  块内容；可空，空则跳过
     * @param budgeted 是否计入数据预算
     */
    private static void add(List<ReactProjection.TaggedBlock> blocks, String tag, @Nullable Object payload,
                            boolean budgeted) {
        if (Objects.isNull(payload)) {
            return;
        }

        if (payload instanceof List<?> list && Collections.isEmpty(list)) {
            return;
        }

        blocks.add(new ReactProjection.TaggedBlock(tag, payload, budgeted));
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
        List<ReactProjection.SourcedEntry> bound = sourcedEntries(request.node().inputs());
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
            .map(entry -> inputField(entry.getKey(), entry.getValue(), request.node().inputs().get(entry.getKey())))
            .toList();
    }

    /**
     * 单个 input 字段：声明、绑定值和是否缺失。
     *
     * @param name  字段名
     * @param spec  契约声明
     * @param bound 当前绑定值；未绑定时可空
     * @return 字段投影
     */
    private ReactProjection.InputFieldView inputField(String name, InputSpec spec, @Nullable Sourced<?> bound) {
        boolean missing = Objects.isNull(bound) && spec.isRequired();
        return new ReactProjection.InputFieldView(
            name,
            spec.isRequired(),
            Strings.blankToNull(spec.getFrom()),
            Strings.blankToNull(spec.getProvider()),
            Objects.isNull(bound) ? null : visible(bound),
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
        List<ReactProjection.SourcedEntry> written = sourcedEntries(request.node().outputs());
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
     * 组装 {@code upstream_evidence}：上游节点查询结果原文；超过 token 上限时按预览字符预算保结构裁剪。
     *
     * @param request 组装入参
     * @return 上游结果列表；没有时为 {@code null}
     */
    private @Nullable List<ReactProjection.UpstreamEvidenceView> upstreamEvidence(PromptAssembleRequest request) {
        if (Collections.isEmpty(request.upstream())) {
            return null;
        }

        return request.upstream().stream()
            .map(item -> new ReactProjection.UpstreamEvidenceView(item.nodeId(), item.evidenceId(), item.tool(),
                item.key(), item.path(), clipUpstream(item.value())))
            .toList();
    }

    /**
     * 上游证据单条：token 未超上限时原样返回；超了再用预览字符预算保结构裁剪。
     *
     * @param value 原值；可空
     * @return JSON 节点
     */
    private JsonNode clipUpstream(@Nullable Object value) {
        JsonNode node = JSON.obj2node(value);
        if (Objects.isNull(node) || node.isNull()) {
            return JsonNodeFactory.instance.objectNode();
        }
        if (tokenMeter.count(node) <= runtimeProperties.getReact().getUpstreamItemMaxTokens()) {
            return node;
        }
        return JSON.str2node(JsonClip.of(node, runtimeProperties.getReact().getPreviewMaxChars()));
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

        return emptyToNull(sourcedEntries(runtimeStateFacade.outputsOf(request.node().turn(), request.dependsOn())));
    }

    /**
     * 组装 {@code shared}：任务记忆与会话记忆中的共享值。
     *
     * @param request 组装入参
     * @return 共享值投影；两边都空时为 {@code null}
     */
    private ReactProjection.@Nullable SharedView shared(PromptAssembleRequest request) {
        List<ReactProjection.SourcedEntry> task = sourcedEntries(request.node().turn().shared());
        List<ReactProjection.SourcedEntry> session = sourcedEntries(request.node().turn().sessionShared());
        if (Collections.isEmpty(task) && Collections.isEmpty(session)) {
            return null;
        }

        return new ReactProjection.SharedView(emptyToNull(task), emptyToNull(session));
    }

    /**
     * 组装 {@code prior}：开任务时写入的任务前情切片。
     *
     * @param request 组装入参
     * @return 任务前情投影；没有 Prior 或全空时为 {@code null}
     */
    private ReactProjection.@Nullable PriorView prior(PromptAssembleRequest request) {
        Prior prior = request.node().turn().prior().orElse(null);
        if (Objects.isNull(prior)) {
            return null;
        }

        List<ReactProjection.PriorTaskView> tasks = prior.tasks().stream()
            .map(record -> new ReactProjection.PriorTaskView(
                record.taskId(), Strings.blankToNull(record.goal()), record.status(), Strings.blankToNull(record.summary()),
                Strings.blankToNull(record.request()),
                Optional.ofNullable(record.rejected())
                    .map(rejected -> new ReactProjection.RejectedView(rejected.toolName(), rejected.args()))
                    .orElse(null)
            ))
            .toList();
        List<ReactProjection.PriorEntityView> entities = prior.entities().entrySet().stream()
            .map(entry -> new ReactProjection.PriorEntityView(
                entry.getKey(), entry.getValue().displayName(), Strings.blankToNull(entry.getValue().taskId())
            ))
            .toList();
        if (Collections.isEmpty(tasks) && Collections.isEmpty(entities)) {
            return null;
        }

        return new ReactProjection.PriorView(emptyToNull(tasks), emptyToNull(entities));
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
     * 组装 {@code delegate_result}：读出后从节点便签清掉。
     *
     * @param request 组装入参
     * @return 委派结果投影；无便签或无法解析时为 {@code null}
     */
    private ReactProjection.@Nullable DelegateResultView delegateResult(PromptAssembleRequest request) {
        Object raw = request.node().note(NodeNoteKey.DELEGATE_RESULT);
        if (Objects.isNull(raw)) {
            return null;
        }

        // 投影不清便签：由组装方确认块进入最终提示词后再清
        DelegateResult result = typedDelegateResult(raw);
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
     * 把便签原值转成 {@link DelegateResult}。
     *
     * @param raw 节点便签原值
     * @return 类型化结果；无法转换时为 {@code null}
     */
    private static @Nullable DelegateResult typedDelegateResult(Object raw) {
        if (raw instanceof DelegateResult typed) {
            return typed;
        }

        try {
            return JSON.convert(raw, DelegateResult.class);
        } catch (RuntimeException ex) {
            log.warn("[Projection] delegateResult convert failed type={}", raw.getClass().getName(), ex);
            return null;
        }
    }

    /**
     * 按配置截断文本摘要。
     *
     * @param text 原文；可空
     * @return 截断后的文本；空白输入为 {@code null}
     */
    private @Nullable String clipText(@Nullable String text) {
        if (Strings.isBlank(text)) {
            return null;
        }
        return RuntimeUtils.clip(text.trim(), runtimeProperties.getReact().getValueSummaryMaxChars());
    }

    /**
     * 把 sourced 值表转成投影条目，值按配置截断。
     *
     * @param values 路径到 sourced 值
     * @return 投影条目列表；输入为空时为空列表
     */
    private List<ReactProjection.SourcedEntry> sourcedEntries(Map<String, Sourced<?>> values) {
        return values.entrySet().stream()
            .map(entry -> new ReactProjection.SourcedEntry(
                entry.getKey(),
                visible(entry.getValue()),
                entry.getValue().source().type(),
                Strings.blankToNull(entry.getValue().source().ref())
            ))
            .toList();
    }

    /**
     * 带源值给模型看的内容：敏感值显示为 {@link ArgsBrief#MASK}，其余按长度上限收成 JSON 节点。
     *
     * @param sourced 带源值
     * @return JSON 节点
     */
    private JsonNode visible(Sourced<?> sourced) {
        return sourced.sensitive() ? JsonNodeFactory.instance.stringNode(ArgsBrief.MASK) : clip(sourced.value());
    }

    /**
     * 把任意值收成 JSON 节点；超长改成占位，不截半截 JSON。
     *
     * @param value 原值；可空
     * @return JSON 节点；空值时为 {@code {}}
     */
    private JsonNode clip(@Nullable Object value) {
        return clip(value, runtimeProperties.getReact().getValueSummaryMaxChars());
    }

    /**
     * 把任意值收成 JSON 节点；超过上限改成占位，不截半截 JSON。
     *
     * @param value 原值；可空
     * @param max   字符上限
     * @return JSON 节点；空值时为 {@code {}}
     */
    private JsonNode clip(@Nullable Object value, int max) {
        JsonNode node = JSON.obj2node(value);
        if (Objects.isNull(node) || node.isNull()) {
            return JsonNodeFactory.instance.objectNode();
        }

        String raw = JSON.obj2str(node);
        if (raw.length() <= max) {
            return node;
        }

        // 超长不截半截 JSON，改成占位统计
        Integer items = node.isArray() ? node.size() : null;
        Integer fields = node.isObject() ? node.size() : null;
        return JSON.obj2node(new ReactProjection.OmittedValue(true, raw.length(), items, fields));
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
