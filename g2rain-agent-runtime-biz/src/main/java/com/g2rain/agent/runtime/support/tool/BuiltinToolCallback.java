package com.g2rain.agent.runtime.support.tool;


import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * 带元数据的内置工具回调：装饰原始 {@link ToolCallback}，附带类别、动作与步骤标题。
 *
 * <p>定义、元数据与 call 全部委托 {@code delegate}；额外暴露 category/action/step。
 * call 前会把「Schema 是数组、模型传成 JSON 数组字符串」的顶层入参还原为数组。入参 schema 在构造时解析一次。
 * 例：写节点产出 → category=NODE、action=OUTPUT、step=STEP_OUTPUT。</p>
 *
 * @param delegate 被装饰的 Spring AI 工具回调
 * @param category 工具类别；来自 {@link BuiltinToolKind}，未标注时为空
 * @param action   工具动作；来自 {@link BuiltinToolKind}，未标注时为空
 * @param step     步骤标题文案；来自 {@link BuiltinToolKind#step()}，未标注时为缺省「调用工具」
 * @param argNames    参数角色到参数名；没有标注时为空表
 * @param inputSchema 构造时解析的入参 schema；没有或非法时为 {@code null}
 * @author alpha
 * @since 2026/8/29
 */
public record BuiltinToolCallback(ToolCallback delegate, @Nullable BuiltinToolCategory category,
                                  @Nullable BuiltinToolAction action, RuntimeMessage step,
                                  Map<BuiltinArg.Role, String> argNames,
                                  @Nullable JsonNode inputSchema) implements ToolCallback {

    /**
     * JSON Schema 关键字：对象属性表。
     */
    private static final String SCHEMA_PROPERTIES = "properties";

    /**
     * JSON Schema 关键字：类型。
     */
    private static final String SCHEMA_TYPE = "type";

    /**
     * JSON Schema 类型值：数组。
     */
    private static final String SCHEMA_TYPE_ARRAY = "array";

    /**
     * JSON 数组文本的起始字符。
     */
    private static final String JSON_ARRAY_OPEN = "[";

    /**
     * 入参与 schema 编解码。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 入参 schema 只解析一次；传入值忽略，改由委托方定义文本解析。
     *
     * @param delegate    被装饰的工具回调
     * @param category    工具类别
     * @param action      工具动作
     * @param step        步骤标题
     * @param argNames    参数角色到参数名
     * @param inputSchema 占位，由定义文本覆盖
     */
    public BuiltinToolCallback {
        inputSchema = parseSchema(delegate);
    }

    /**
     * 带参数角色的构造。入参 schema 在规范构造里从委托方解析，这里不另传。
     *
     * @param delegate 原始工具回调
     * @param category 工具类别；可空
     * @param action   工具动作；可空
     * @param step     步骤标题
     * @param argNames 参数角色到参数名
     */
    public BuiltinToolCallback(ToolCallback delegate, @Nullable BuiltinToolCategory category,
                               @Nullable BuiltinToolAction action, RuntimeMessage step,
                               Map<BuiltinArg.Role, String> argNames) {
        this(delegate, category, action, step, argNames, null);
    }

    /**
     * 不解析参数角色的构造：角色表为空。
     *
     * @param delegate 原始工具回调
     * @param category 工具类别；可空
     * @param action   工具动作；可空
     * @param step     步骤标题
     */
    public BuiltinToolCallback(ToolCallback delegate, @Nullable BuiltinToolCategory category,
                               @Nullable BuiltinToolAction action, RuntimeMessage step) {
        this(delegate, category, action, step, Map.of(), null);
    }

    /**
     * 由 {@link BuiltinToolKind} 展开类别、动作与步骤标题的便捷构造。
     * <p>
     * kind 为空时 category/action 均为 {@code null}，step 为 {@link RuntimeMessage#STEP_TOOL_DEFAULT}。
     *
     * @param delegate 原始工具回调
     * @param kind     方法上的种类注解；可空
     */
    public BuiltinToolCallback(ToolCallback delegate, @Nullable BuiltinToolKind kind) {
        this(delegate, kind, null);
    }

    /**
     * 由种类注解与方法参数上的 {@link BuiltinArg} 展开元数据。
     *
     * @param delegate 原始工具回调
     * @param kind     方法上的种类注解；可空
     * @param method   声明 {@link BuiltinArg} 的方法；可空
     */
    public BuiltinToolCallback(ToolCallback delegate, @Nullable BuiltinToolKind kind, @Nullable Method method) {
        this(
            delegate,
            Objects.isNull(kind) ? null : kind.category(),
            Objects.isNull(kind) ? null : kind.action(),
            Objects.isNull(kind) ? RuntimeMessage.STEP_TOOL_DEFAULT : kind.step(),
            argNames(method),
            null
        );
    }

    /**
     * 从方法参数上的 {@link BuiltinArg} 收集角色到参数名。
     *
     * @param method 工具方法；可空
     * @return 角色到参数名；没有标注时为空表
     */
    private static Map<BuiltinArg.Role, String> argNames(@Nullable Method method) {
        if (Objects.isNull(method)) {
            return Map.of();
        }

        Map<BuiltinArg.Role, String> names = new EnumMap<>(BuiltinArg.Role.class);
        for (Parameter parameter : method.getParameters()) {
            BuiltinArg mark = parameter.getAnnotation(BuiltinArg.class);
            if (Objects.isNull(mark)) {
                continue;
            }

            // 参数名即工具入参键（编译保留 -parameters）
            names.put(mark.role(), parameter.getName());
        }
        return Map.copyOf(names);
    }

    /**
     * 按角色取内置工具参数名。
     *
     * @param role 参数角色
     * @return 参数名；该方法没有该角色时为 {@code null}
     */
    public @Nullable String arg(BuiltinArg.Role role) {
        return argNames.get(role);
    }

    /**
     * 工具种类：能力工具取其 {@link com.g2rain.agent.runtime.spi.CapabilitySpec#kind()}，其余按类别对应。
     *
     * @return 工具种类；未标类别时为空
     */
    public @Nullable ToolKind toolKind() {
        if (delegate instanceof CapabilityToolCallback capability) {
            return capability.spec().kind();
        }

        if (Objects.isNull(category)) {
            return null;
        }

        return switch (category) {
            case CONTROL -> ToolKind.CONTROL;
            case ENV -> ToolKind.ENV;
            case SESSION -> ToolKind.SESSION;
            case NODE -> ToolKind.NODE;
            // 能力工具的种类由 CapabilitySpec 声明，未包装能力回调时无从得知
            case CAPABILITY -> null;
        };
    }

    /**
     * 结果是否为外部内容：能力工具取其 {@link com.g2rain.agent.runtime.spi.CapabilitySpec#external()}，其余为否。
     *
     * @return 外部内容为 {@code true}
     */
    public boolean external() {
        return delegate instanceof CapabilityToolCallback capability && capability.spec().external();
    }

    /**
     * 转发工具定义（名称、描述、入参 JSON Schema）。
     *
     * @return 委托方的 ToolDefinition
     */
    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    /**
     * 转发工具元数据（如是否直接返回结果等框架标记）。
     *
     * @return 委托方的 ToolMetadata
     */
    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    /**
     * 无 ToolContext 的调用：数组入参归一化后转发给委托方。
     *
     * @param toolInput 模型给出的工具入参 JSON 字符串
     * @return 工具执行结果字符串
     */
    @Override
    public String call(String toolInput) {
        return delegate.call(normalize(toolInput));
    }

    /**
     * 带 ToolContext 的调用：数组入参归一化后转发给委托方（内置工具常从此取会话/任务上下文）。
     *
     * @param toolInput   工具入参 JSON
     * @param toolContext Spring AI 工具上下文；可空
     * @return 工具执行结果字符串
     */
    @Override
    public String call(String toolInput, @Nullable ToolContext toolContext) {
        return delegate.call(normalize(toolInput), toolContext);
    }

    /**
     * 按构造时解析好的入参 Schema 归一化数组参数。
     *
     * @param toolInput 原始入参 JSON
     * @return 归一化后的入参
     */
    private String normalize(String toolInput) {
        return normalizeArrayArgs(toolInput, inputSchema);
    }

    /**
     * 解析委托方的入参 schema。
     *
     * @param delegate 被装饰的工具回调
     * @return 解析结果；没有定义、空白或非法时为 {@code null}
     */
    private static @Nullable JsonNode parseSchema(ToolCallback delegate) {
        try {
            String json = delegate.getToolDefinition().inputSchema();
            if (Strings.isBlank(json)) {
                return null;
            }

            return JSON.parse(json);
        } catch (RuntimeException ex) {
            // 没有定义或 schema 非法：按无 schema，收窄与数组还原都跳过
            return null;
        }
    }

    /**
     * 把「Schema 定义为数组、模型却传成 JSON 数组字符串」的顶层入参还原为数组。
     *
     * <p>只处理顶层属性，且仅在值为字符串、去空白后以 {@code [} 开头并能解析成 JSON 数组时替换；
     * 其余情况（入参非法、无需转换）一律原样返回。</p>
     *
     * @param toolInput 模型给出的工具入参 JSON
     * @param schema    构造时解析的入参 schema；可空
     * @return 归一化后的入参；未发生替换时返回原字符串
     */
    private static String normalizeArrayArgs(String toolInput, @Nullable JsonNode schema) {
        if (Strings.isBlank(toolInput) || Objects.isNull(schema)) {
            return toolInput;
        }

        try {
            JsonNode properties = schema.path(SCHEMA_PROPERTIES);
            if (!(JSON.parse(toolInput) instanceof ObjectNode args) || !properties.isObject()) {
                return toolInput;
            }

            boolean changed = false;
            for (Map.Entry<String, JsonNode> property : properties.properties()) {
                JsonNode value = args.get(property.getKey());
                JsonNode type = property.getValue().path(SCHEMA_TYPE);
                if (!type.isString() || !SCHEMA_TYPE_ARRAY.equals(type.asString())
                    || Objects.isNull(value) || !value.isString()) {
                    continue;
                }

                String text = value.asString().strip();
                if (!text.startsWith(JSON_ARRAY_OPEN)) {
                    continue;
                }

                JsonNode parsed = JSON.parse(text);
                if (parsed.isArray()) {
                    args.set(property.getKey(), parsed);
                    changed = true;
                }
            }

            return changed ? args.toString() : toolInput;
        } catch (RuntimeException ex) {
            return toolInput;
        }
    }
}
