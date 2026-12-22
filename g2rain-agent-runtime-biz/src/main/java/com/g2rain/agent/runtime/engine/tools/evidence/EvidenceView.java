package com.g2rain.agent.runtime.engine.tools.evidence;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.JsonClip;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 超限成功报文给模型的证据视图，以及回读页、回读值的组装。
 *
 * <p>预览沿用保结构裁剪。完整报文不在这里，模型按提示用回读工具再取。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
public final class EvidenceView {

    /**
     * 证据 id。
     */
    public static final String EVIDENCE_ID = "evidenceId";

    /**
     * 是否只给出部分内容。
     */
    public static final String PARTIAL = "partial";

    /**
     * 结构摘要。
     */
    public static final String SHAPE = "shape";

    /**
     * 保结构预览。
     */
    public static final String PREVIEW = "preview";

    /**
     * 如何读完整内容。
     */
    public static final String READ = "read";

    /**
     * 读取路径；整份为空串。
     */
    public static final String PATH = "path";

    /**
     * 数组总条数。
     */
    public static final String TOTAL = "total";

    /**
     * 本页起始下标。
     */
    public static final String OFFSET = "offset";

    /**
     * 下一页起始下标；没有下一页为空。
     */
    public static final String NEXT = "next";

    /**
     * 是否还有未返回的条目。
     */
    public static final String MORE = "more";

    /**
     * 本页条目。
     */
    public static final String ITEMS = "items";

    /**
     * 非数组的值。
     */
    public static final String VALUE = "value";

    /**
     * 文本类型名。
     */
    static final String TYPE_STRING = "string";

    /**
     * 数值类型名。
     */
    static final String TYPE_NUMBER = "number";

    /**
     * 布尔类型名。
     */
    static final String TYPE_BOOLEAN = "boolean";

    /**
     * 空值类型名。
     */
    static final String TYPE_NULL = "null";

    /**
     * 对象类型名。
     */
    static final String TYPE_OBJECT = "object";

    /**
     * 数组类型名。
     */
    static final String TYPE_ARRAY = "array";

    /**
     * 对象字段过多时的省略键。
     */
    static final String ELLIPSIS = "…";

    /**
     * 空数组的摘要。
     */
    private static final String ARRAY_EMPTY = "array(0)";

    /**
     * 非空数组的摘要，依次为长度和首元素。
     */
    private static final String ARRAY_OF = "array(%d) of %s";

    /**
     * 把预览文本解析回节点。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 响应信封中对模型无意义的字段。
     */
    private static final List<String> ENVELOPE_NOISE = List.of("requestId", "requestTime");

    /**
     * 静态构建工具，禁止实例化。
     */
    private EvidenceView() {

    }

    /**
     * 给模型看的结果：去掉响应信封噪声，超出 token 上限时改为证据视图；未改动时沿用原文。
     *
     * @param text       工具返回原文
     * @param data       解析后的 JSON；非 JSON 返回为文本节点
     * @param evidenceId 这条结果的证据 id
     * @param cfg        回读与 token 上限配置
     * @param tokenMeter 判断报文是否超限
     * @return 给模型的文本
     */
    public static String visible(String text, JsonNode data, String evidenceId, RuntimeProperties.React cfg,
                                 TokenMeter tokenMeter) {
        int cap = cfg.getObservationMaxTokens();
        if (data.isString()) {
            return tokenMeter.count(data) <= cap ? text : JSON.obj2str(EvidenceView.of(evidenceId, data, cfg));
        }

        JsonNode shown = withoutEnvelope(data);
        if (tokenMeter.count(shown) <= cap) {
            return shown == data ? text : JSON.obj2str(shown);
        }
        return JSON.obj2str(EvidenceView.of(evidenceId, shown, cfg));
    }

    /**
     * 去掉响应信封中对模型无意义的字段；不是对象或没有噪声字段时原样返回。
     *
     * @param data 解析后的 JSON
     * @return 去噪后的副本，或原节点
     */
    private static JsonNode withoutEnvelope(JsonNode data) {
        if (!(data instanceof ObjectNode object) || ENVELOPE_NOISE.stream().noneMatch(object::has)) {
            return data;
        }

        ObjectNode trimmed = object.deepCopy();
        ENVELOPE_NOISE.forEach(trimmed::remove);
        return trimmed;
    }

    /**
     * 组装证据视图。
     *
     * <pre>{@code
     * ObjectNode view = EvidenceView.of(evidenceId, payload, react);
     * }</pre>
     *
     * @param evidenceId 证据 id
     * @param payload    完整报文
     * @param cfg        结构深度、字段上限和预览字符预算
     * @return 证据视图
     */
    public static ObjectNode of(String evidenceId, JsonNode payload, RuntimeProperties.React cfg) {
        ObjectNode view = JsonNodeFactory.instance.objectNode();
        view.put(EVIDENCE_ID, evidenceId);
        view.put(PARTIAL, true);
        view.set(SHAPE, shape(payload, cfg.getShapeMaxDepth(), cfg.getShapeMaxFields()));
        // 预览是合法 JSON，嵌回视图而不是再包一层字符串
        view.set(PREVIEW, JSON.parse(JsonClip.of(payload, cfg.getPreviewMaxChars())));
        view.put(READ, ModelHint.EVIDENCE_READ.text());
        return view;
    }

    /**
     * 截短条目中过长的文本并注明原文长度，结构与其他值不变；没有过长文本时返回原节点。
     *
     * @param item     条目；不修改
     * @param maxChars 单个文本保留的字符数
     * @return 截短后的副本，或原节点
     */
    public static JsonNode clipTexts(JsonNode item, int maxChars) {
        if (item.isString()) {
            return item.asString().length() > maxChars ? clipped(item.asString(), maxChars) : item;
        }

        Map<String, String> texts = new LinkedHashMap<>();
        JSON.walk(item, JsonCodec.Order.DEPTH_FIRST, (path, node, _) -> {
            if (node.isString() && node.asString().length() > maxChars) {
                texts.put(path, node.asString());
            }
            return JsonCodec.Visit.CONTINUE;
        });
        if (texts.isEmpty()) {
            return item;
        }

        JsonNode copy = item.deepCopy();
        texts.forEach((path, value) -> JSON.upsertNode(copy, path, clipped(value, maxChars)));
        return copy;
    }

    /**
     * 截短的文本，带原文长度说明。
     *
     * @param value    原文
     * @param maxChars 保留的字符数
     * @return 文本节点
     */
    private static JsonNode clipped(String value, int maxChars) {
        return text(ModelHint.TEXT_CLIPPED.text(
            "length", Integer.toString(value.length()),
            "text", value.substring(0, Math.max(0, maxChars))));
    }

    /**
     * 数组的一页。
     *
     * @param evidenceId 证据 id
     * @param path       路径；整份为空
     * @param total      数组总条数
     * @param offset     本页起始下标
     * @param next       下一页起始下标；没有下一页为空
     * @param more       是否还有后续条目
     * @param items      本页条目
     * @return 回读页
     */
    public static ObjectNode page(String evidenceId, @Nullable String path, int total, int offset,
                                  @Nullable Integer next, boolean more, List<JsonNode> items) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put(EVIDENCE_ID, evidenceId);
        node.put(PATH, Objects.toString(path, ""));
        node.put(TOTAL, total);
        node.put(OFFSET, offset);
        if (Objects.isNull(next)) {
            node.putNull(NEXT);
        } else {
            node.put(NEXT, next);
        }
        node.put(MORE, more);
        ArrayNode array = node.putArray(ITEMS);
        for (JsonNode item : items) {
            array.add(item);
        }
        return node;
    }

    /**
     * 非数组的一个值。
     *
     * @param evidenceId 证据 id
     * @param path       路径；整份为空
     * @param value      值；超限时为该子树的证据视图
     * @return 回读值
     */
    public static ObjectNode value(String evidenceId, @Nullable String path, JsonNode value) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put(EVIDENCE_ID, evidenceId);
        node.put(PATH, Objects.toString(path, ""));
        node.set(VALUE, value);
        return node;
    }

    /**
     * 生成结构摘要。深度用尽时只写类型名。字段超过上限时用省略标记写出还剩几个。不改传入的节点。
     *
     * @param payload   报文；空节点写成 {@code null}
     * @param maxDepth  展开层数；小于 1 时根节点只写类型名
     * @param maxFields 单个对象最多列出的字段数
     * @return 对象为对象节点，数组和标量为文本节点
     */
    static JsonNode shape(@Nullable JsonNode payload, int maxDepth, int maxFields) {
        if (Objects.isNull(payload) || payload.isNull() || payload.isMissingNode()) {
            return text(TYPE_NULL);
        }

        // 显式栈：一层一个帧，嵌套再深也不占用调用栈
        Deque<Frame> stack = new ArrayDeque<>();
        Frame root = new Frame(payload, maxDepth, null, null);
        stack.push(root);
        while (!stack.isEmpty()) {
            Frame frame = stack.peek();
            if (!frame.expanded) {
                // 标量、数组，以及深度用尽的对象，当场写成叶子
                if (frame.depth < 1 || !frame.node.isObject()) {
                    frame.result = leaf(frame.node, frame.depth, maxFields);
                    stack.pop();
                    place(frame);
                    continue;
                }

                frame.expanded = true;
                frame.building = JsonNodeFactory.instance.objectNode();
                List<String> keys = new ArrayList<>();
                int total = 0;
                for (Map.Entry<String, JsonNode> property : frame.node.properties()) {
                    total++;
                    if (keys.size() < maxFields) {
                        keys.add(property.getKey());
                    }
                }
                frame.more = total - keys.size();
                // 倒序压栈，弹出时字段顺序与原文一致
                for (int i = keys.size() - 1; i >= 0; i--) {
                    String key = keys.get(i);
                    stack.push(new Frame(frame.node.get(key), frame.depth - 1, frame.building, key));
                }
                continue;
            }

            if (frame.more > 0 && Objects.nonNull(frame.building)) {
                frame.building.put(ELLIPSIS, ModelHint.SHAPE_MORE_FIELDS.text("count", Integer.toString(frame.more)));
            }
            frame.result = frame.building;
            stack.pop();
            place(frame);
        }

        return Objects.isNull(root.result) ? text(TYPE_NULL) : root.result;
    }

    /**
     * 数组或标量的摘要；对象在深度用尽时只写类型名。
     *
     * @param node      当前节点
     * @param depth     剩余可展开层数
     * @param maxFields 首元素为对象时列出的字段上限
     * @return 文本节点
     */
    private static JsonNode leaf(JsonNode node, int depth, int maxFields) {
        if (!node.isArray()) {
            return text(typeOf(node));
        }
        if (depth < 1) {
            return text(TYPE_ARRAY);
        }
        if (node.isEmpty()) {
            return text(ARRAY_EMPTY);
        }

        JsonNode first = node.get(0);
        String element = first.isObject() ? fieldsOf(first, maxFields) : typeOf(first);
        return text(ARRAY_OF.formatted(node.size(), element));
    }

    /**
     * 对象首元素的字段列表，超上限时末尾加省略号。
     *
     * @param object    首元素
     * @param maxFields 最多列出的字段数
     * @return {@code {a, b, …}} 形式
     */
    private static String fieldsOf(JsonNode object, int maxFields) {
        List<String> names = new ArrayList<>();
        int total = 0;
        for (Map.Entry<String, JsonNode> property : object.properties()) {
            total++;
            if (names.size() < maxFields) {
                names.add(property.getKey());
            }
        }
        if (total > names.size()) {
            names.add(ELLIPSIS);
        }
        return "{" + String.join(", ", names) + "}";
    }

    /**
     * 节点的类型名。
     *
     * @param node 节点
     * @return 类型名
     */
    private static String typeOf(JsonNode node) {
        if (node.isString()) {
            return TYPE_STRING;
        }
        if (node.isNumber()) {
            return TYPE_NUMBER;
        }
        if (node.isBoolean()) {
            return TYPE_BOOLEAN;
        }
        if (node.isArray()) {
            return TYPE_ARRAY;
        }
        if (node.isObject()) {
            return TYPE_OBJECT;
        }
        return TYPE_NULL;
    }

    /**
     * 把子摘要写回父对象。根帧没有父对象。
     *
     * @param frame 已算出摘要的帧
     */
    private static void place(Frame frame) {
        if (Objects.nonNull(frame.into) && Objects.nonNull(frame.key) && Objects.nonNull(frame.result)) {
            frame.into.set(frame.key, frame.result);
        }
    }

    /**
     * 文本节点。
     *
     * @param value 文本
     * @return 文本节点
     */
    private static JsonNode text(String value) {
        return JsonNodeFactory.instance.stringNode(value);
    }

    /**
     * 遍历栈上的一帧。
     */
    private static final class Frame {

        /**
         * 当前节点。
         */
        private final JsonNode node;

        /**
         * 剩余可展开层数。
         */
        private final int depth;

        /**
         * 父对象；根帧为空。
         */
        private final @Nullable ObjectNode into;

        /**
         * 写回父对象时的字段名；根帧为空。
         */
        private final @Nullable String key;

        /**
         * 对象是否已经展开过子节点。
         */
        private boolean expanded;

        /**
         * 正在组装的对象摘要。
         */
        private @Nullable ObjectNode building;

        /**
         * 未列入摘要的字段数。
         */
        private int more;

        /**
         * 本帧摘要。
         */
        private @Nullable JsonNode result;

        /**
         * @param node  当前节点
         * @param depth 剩余层数
         * @param into  父对象；根帧为空
         * @param key   字段名；根帧为空
         */
        private Frame(JsonNode node, int depth, @Nullable ObjectNode into, @Nullable String key) {
            this.node = node;
            this.depth = depth;
            this.into = into;
            this.key = key;
        }
    }
}
