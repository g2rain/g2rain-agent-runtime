package com.g2rain.agent.runtime.domain.tool;


import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.spi.Notice;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 一次待执行工具调用的可变入参包。
 * <p>
 * 绑定执行上下文、工具名与参数，并在构造时从回调列表里按名匹配 {@link ToolCallback}。
 * 参数只解析一次：业务工具由参数规范拦截器解析后经 {@link #args(ObjectNode)} 存入，拦截器在
 * {@link #args()} 这棵树上原地改写；真正调用工具时才由 {@link #arguments()} 序列化一次。
 *
 * @author alpha
 * @since 2026/8/21
 */
@Slf4j
public final class ToolInvokeRequest {

    /**
     * 参数序列化与原文解析。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 空参数原文。
     */
    private static final String EMPTY_OBJECT = "{}";

    /**
     * 工具执行上下文（节点运行时）。
     */
    private final ToolExecutionContext context;

    /**
     * 匹配到的工具回调；回调列表中无同名工具时为 {@code null}。
     */
    private final ToolCallback toolCallback;

    /**
     * 工具的注册名称。
     */
    private final String toolName;

    /**
     * 按原文生成的指纹；参数树存在时改按树计算。
     */
    private final String rawFingerprint;

    /**
     * 当前工具使用的契约；可为空，例如内置控制工具路径。
     */
    private final @Nullable ToolSpec contract;

    /**
     * 模型给出的参数原文。
     */
    private final String rawArguments;

    /**
     * 参数树：解析一次后由各拦截器原地改写；尚未解析或原文不是 JSON 对象时为空。
     */
    private @Nullable ObjectNode args;

    /**
     * 写工具完成调用前登记的证据 id；读工具和未真正调用的短路路径为空。
     */
    private @Nullable String evidenceId;

    /**
     * 工具实际执行的耗时（毫秒）；被拦截器短路、未真正调用时为空。
     */
    private @Nullable Long durationMs;

    /**
     * 本次调用标识；构造时生成，之后不变。
     */
    private final String callId;

    /**
     * ArgBinding 写入的参数来源（paramPath → Source）。
     */
    private final Map<String, Source> argSources = new LinkedHashMap<>();

    /**
     * 附加检查放行时给出的警告。
     */
    private final List<Notice> notices = new ArrayList<>();

    /**
     * 本次调用缓存的工作树；拦截期间节点状态不变，只构建一次。
     */
    private @Nullable JsonNode workingTree;

    /**
     * 组装调用请求并绑定工具回调；调用标识由运行时生成。
     *
     * @param context  执行上下文
     * @param callback 可用工具回调
     * @param args     参数 JSON
     */
    public ToolInvokeRequest(ToolExecutionContext context, ToolCallback callback, String args) {
        this(context, callback, args, RuntimeUtils.uuid());
    }

    /**
     * 组装调用请求并绑定工具回调；指定调用标识。
     *
     * <p>审批确认派发时传入被拦下那次的 callId，使拦截记录、调用记录与证据共用同一 id。</p>
     *
     * @param context  执行上下文
     * @param callback 可用工具回调
     * @param args     参数 JSON
     * @param callId   本次调用标识
     */
    public ToolInvokeRequest(ToolExecutionContext context, ToolCallback callback, String args, String callId) {
        this.context = context;
        this.toolCallback = callback;
        this.toolName = callback.getToolDefinition().name();
        this.contract = skillTool();
        this.rawArguments = args;
        this.rawFingerprint = ToolExecutionContext.fingerprintOf(toolName, args);
        this.callId = callId;
    }

    /**
     * @return 本次调用标识
     */
    public String callId() {
        return this.callId;
    }

    /**
     * 记录预写阶段创建的证据标识。
     *
     * <p>该标识用于把调用前登记与调用后结果关联起来；方法本身不创建证据，也不改变工具状态。</p>
     *
     * @param evidenceId 预写证据 id
     */
    public void evidenceId(String evidenceId) {
        this.evidenceId = evidenceId;
    }

    /**
     * @return 写工具证据 id；可空
     */
    public @Nullable String evidenceId() {
        return this.evidenceId;
    }

    /**
     * 记录附加检查放行时给出的警告。
     *
     * @param notices 警告
     */
    public void notices(List<Notice> notices) {
        this.notices.addAll(notices);
    }

    /**
     * @return 附加检查放行时给出的警告；没有为空列表
     */
    public List<Notice> notices() {
        return List.copyOf(this.notices);
    }

    /**
     * 记录工具实际执行的耗时。
     *
     * @param durationMs 耗时毫秒
     */
    public void durationMs(long durationMs) {
        this.durationMs = durationMs;
    }

    /**
     * @return 工具实际执行的耗时（毫秒）；未真正调用为空
     */
    public @Nullable Long durationMs() {
        return this.durationMs;
    }

    /**
     * 记录一个参数路径的来源证明。
     *
     * <p>空白路径不会写入来源表；同一路径再次绑定时以后一次来源为准，便于参数改写后保持
     * 来源与最终参数同步。</p>
     *
     * @param paramPath 参数路径
     * @param source    来源证明
     */
    public void argSource(String paramPath, Source source) {
        if (Strings.isNotBlank(paramPath)) {
            this.argSources.put(paramPath, source);
        }
    }

    /**
     * @return 参数来源表
     */
    public Map<String, Source> argSources() {
        return this.argSources;
    }

    /**
     * 工具的注册名称。
     *
     * @return 工具的注册名称
     */
    public String toolName() {
        return this.toolName;
    }

    /**
     * 当前调用的稳定参数指纹：参数树存在时按树计算（反映拦截器的改写），否则用原文指纹。
     *
     * @return 工具名与规范化参数生成的指纹
     */
    public String fingerprint() {
        return Objects.nonNull(args) ? ToolExecutionContext.fingerprintOf(toolName, args) : rawFingerprint;
    }

    /**
     * 模型给出的参数原文；空白时返回 "{}"。供参数规范拦截器做唯一一次解析。
     *
     * @return 参数原文
     */
    public String rawArguments() {
        return Strings.defaultIfBlank(rawArguments, EMPTY_OBJECT);
    }

    /**
     * 存入解析并清理后的参数树，之后各拦截器在这棵树上原地改写。
     *
     * @param normalized 参数树
     */
    public void args(ObjectNode normalized) {
        this.args = normalized;
    }

    /**
     * 参数树：尚未存入时按原文解析一次并缓存；原文不是 JSON 对象或解析失败时缓存空对象，后续拦截器写入不丢。
     *
     * @return 参数树
     */
    public ObjectNode args() {
        if (Objects.nonNull(args)) {
            return args;
        }

        try {
            if (JSON.str2node(rawArguments()) instanceof ObjectNode parsed) {
                this.args = parsed;
                return parsed;
            }
        } catch (RuntimeException ex) {
            // 原文不是合法 JSON：业务工具已由参数规范拦截器拒调，这里缓存空对象供拦截器写常量
            log.debug("tool args parse failed tool={} raw={}", toolName, rawArguments(), ex);
        }

        // 非对象或解析失败也缓存，避免每次返回新空节点导致拦截器写入丢失
        this.args = JsonNodeFactory.instance.objectNode();
        return this.args;
    }

    /**
     * 实际调用工具时使用的参数 JSON：参数树存在时由树序列化，否则返回原文。
     *
     * @return 参数字符串
     */
    public String arguments() {
        return Objects.nonNull(args) ? JSON.obj2str(args) : rawArguments();
    }

    /**
     * 匹配到的工具回调；未匹配则为 {@code null}。
     *
     * @return 工具回调；可空
     */
    public ToolCallback toolCallback() {
        return this.toolCallback;
    }

    /**
     * 执行上下文。
     *
     * @return 工具执行上下文
     */
    public ToolExecutionContext context() {
        return this.context;
    }

    /**
     * 当前工具契约；没有契约时返回空值。
     *
     * @return 工具契约
     */
    public @Nullable ToolSpec contract() {
        return this.contract;
    }

    /**
     * 当前调用是否为写操作。
     *
     * @return 契约为空时为 {@code false}，否则取契约的写判定
     */
    public boolean writes() {
        return Objects.nonNull(contract) && contract.writes();
    }

    /**
     * 取本次调用的工作树；尚未构建时用 builder 构建并缓存。
     *
     * @param builder 工作树构建器，仅缓存为空时调用
     * @return 缓存的工作树
     */
    public JsonNode working(Supplier<JsonNode> builder) {
        if (Objects.nonNull(workingTree)) {
            return workingTree;
        }

        // 拦截期间节点状态不变，同一请求复用同一棵树
        this.workingTree = builder.get();
        return this.workingTree;
    }

    /**
     * 从当前技能契约按工具名取得工具说明。
     *
     * @return 当前 Skill 中同名工具的契约；没有 Skill 或未配置时为 {@code null}
     */
    private @Nullable ToolSpec skillTool() {
        SkillContract skill = context().contract();
        // 内置控制工具没有 Skill 契约，绑定时保持 contract 为空
        if (Objects.isNull(skill)) {
            return null;
        }

        return skill.tool(toolName());
    }
}
