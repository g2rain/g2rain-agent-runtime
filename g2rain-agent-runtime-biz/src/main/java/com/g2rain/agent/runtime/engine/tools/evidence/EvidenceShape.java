package com.g2rain.agent.runtime.engine.tools.evidence;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 报文结构摘要：对象列出字段，数组写成长度和首元素，用显式栈遍历。
 *
 * <p>深度用尽时只写类型名。字段超过上限时用省略标记写出还剩几个。不改传入的节点。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
public final class EvidenceShape {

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
    static final String MORE = "…";

    /**
     * 省略字段的说明，{@code %d} 为未列出的字段数。
     */
    private static final String MORE_TEXT = "另有 %d 个字段";

    /**
     * 空数组的摘要。
     */
    private static final String ARRAY_EMPTY = "array(0)";

    /**
     * 非空数组的摘要，依次为长度和首元素。
     */
    private static final String ARRAY_OF = "array(%d) of %s";

    /**
     * 静态构建工具，禁止实例化。
     */
    private EvidenceShape() {

    }

    /**
     * 生成结构摘要。
     *
     * <pre>{@code
     * JsonNode shape = EvidenceShape.of(payload, 3, 30);
     * }</pre>
     *
     * @param payload   报文；空节点写成 {@code null}
     * @param maxDepth  展开层数；小于 1 时根节点只写类型名
     * @param maxFields 单个对象最多列出的字段数
     * @return 对象为对象节点，数组和标量为文本节点
     */
    public static JsonNode of(@Nullable JsonNode payload, int maxDepth, int maxFields) {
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
                frame.building.put(MORE, MORE_TEXT.formatted(frame.more));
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
            names.add(MORE);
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
