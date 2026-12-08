package com.g2rain.agent.runtime.engine.tools.evidence;

import com.g2rain.agent.runtime.domain.state.task.EvidenceReadMark;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Objects;

/**
 * 回读结果：数组是一页，其它值是单个 value。
 *
 * <p>两种结果都带证据 id 和路径，方便模型接着取下一页或把路径再写细。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
public final class EvidencePage {

    /**
     * 证据 id。
     */
    public static final String EVIDENCE_ID = "evidenceId";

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
     * 解析回读结果。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 静态构建工具，禁止实例化。
     */
    private EvidencePage() {

    }

    /**
     * 从回读结果取出读取位置。认不出回读页或回读值时为空。
     *
     * @param result 返回给模型的 JSON
     * @return 读取标记；没有证据 id 时为空
     */
    public static @Nullable EvidenceReadMark markOf(String result) {
        if (Strings.isBlank(result)) {
            return null;
        }

        try {
            JsonNode node = JSON.str2node(result);
            if (Objects.isNull(node) || !node.isObject()) {
                return null;
            }
            String id = textOf(node.get(EVIDENCE_ID));
            if (Strings.isBlank(id)) {
                return null;
            }
            String path = textOf(node.get(PATH));
            if (node.get(ITEMS) instanceof ArrayNode items) {
                return new EvidenceReadMark(id, path, numberOf(node.get(OFFSET)), items.size());
            }
            if (node.has(VALUE)) {
                return new EvidenceReadMark(id, path, 0, 0);
            }
            return null;
        } catch (RuntimeException _) {
            return null;
        }
    }

    /**
     * 文本字段；缺失或不是文本时为空。
     *
     * @param node 字段值
     * @return 文本；可空
     */
    private static @Nullable String textOf(@Nullable JsonNode node) {
        return Objects.nonNull(node) && node.isString() ? node.asString() : null;
    }

    /**
     * 数值字段；缺失时为 0。
     *
     * @param node 字段值
     * @return 整数
     */
    private static int numberOf(@Nullable JsonNode node) {
        return Objects.nonNull(node) && node.isNumber() ? node.asInt() : 0;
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
     */
    public record Items(String evidenceId, @Nullable String path, int total, int offset, @Nullable Integer next,
                        boolean more, List<JsonNode> items) {

        /**
         * 写成给模型的对象。
         *
         * @return 回读页
         */
        public ObjectNode toJson() {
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
    }

    /**
     * 非数组的一个值。
     *
     * @param evidenceId 证据 id
     * @param path       路径；整份为空
     * @param value      值；超限时为该子树的证据视图
     */
    public record Value(String evidenceId, @Nullable String path, JsonNode value) {

        /**
         * 写成给模型的对象。
         *
         * @return 回读值
         */
        public ObjectNode toJson() {
            ObjectNode node = JsonNodeFactory.instance.objectNode();
            node.put(EVIDENCE_ID, evidenceId);
            node.put(PATH, Objects.toString(path, ""));
            node.set(VALUE, value);
            return node;
        }
    }
}
