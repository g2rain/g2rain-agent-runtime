package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;

/**
 * 计入预算的数据块：超出预算时从最早的条目开始逐条省略，并记下省略条数。
 *
 * <p>块内容为数组时在数组上省略；为对象时按字段顺序在其数组字段上省略。每个数组至少保留最近一条。
 * 有省略时，数组块改写为 {@code {"omitted":N,"items":[...]}}，对象块加 {@code omitted} 字段。</p>
 *
 * @author alpha
 * @since 2026/12/1
 */
final class DataBlock {

    /**
     * 省略条数字段。
     */
    static final String OMITTED = "omitted";

    /**
     * 数组块有省略时，条目所在字段。
     */
    static final String ITEMS = "items";

    /**
     * 序列化块内容。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 块标签。
     */
    private final String tag;

    /**
     * 块内容：数组或对象。
     */
    private final JsonNode body;

    /**
     * 已省略的条数。
     */
    private int omitted;

    /**
     * @param tag     块标签
     * @param payload 投影 record 或列表
     */
    DataBlock(String tag, Object payload) {
        this.tag = tag;
        this.body = JSON.obj2node(payload);
    }

    /**
     * @return 块标签
     */
    String tag() {
        return tag;
    }

    /**
     * @return 已省略的条数
     */
    int omitted() {
        return omitted;
    }

    /**
     * 省略一条最早的条目。
     *
     * @return 省略成功为 {@code true}；每个数组都只剩一条时为 {@code false}
     */
    boolean trimOldest() {
        ArrayNode items = trimmable();
        if (items == null) {
            return false;
        }

        items.remove(0);
        omitted++;
        return true;
    }

    /**
     * {@code <tag>{json}</tag>} 一块，末尾换行；有省略时带上省略条数。
     *
     * @return 带标签文本
     */
    String render() {
        JsonNode out = body;
        if (omitted > 0) {
            if (body instanceof ObjectNode object) {
                object.put(OMITTED, omitted);
            } else {
                ObjectNode wrapped = JsonNodeFactory.instance.objectNode();
                wrapped.put(OMITTED, omitted);
                wrapped.set(ITEMS, body);
                out = wrapped;
            }
        }

        return "<" + tag + ">" + JSON.obj2str(out) + "</" + tag + ">\n";
    }

    /**
     * 第一个还能省略的数组：自身是数组时取自身，是对象时按字段顺序取数组字段。
     *
     * @return 多于一条的数组；没有时为 {@code null}
     */
    private @Nullable ArrayNode trimmable() {
        if (body instanceof ArrayNode array) {
            return array.size() > 1 ? array : null;
        }

        for (Map.Entry<String, JsonNode> property : body.properties()) {
            if (property.getValue() instanceof ArrayNode array && array.size() > 1) {
                return array;
            }
        }

        return null;
    }
}
