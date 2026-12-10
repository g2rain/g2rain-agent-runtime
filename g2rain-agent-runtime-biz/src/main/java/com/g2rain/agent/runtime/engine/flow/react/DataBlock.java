package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 计入预算的数据块：超出 token 预算时从最早的条目开始逐条省略，并记下省略条数。
 *
 * <p>块内容为数组时在数组上省略；为对象时按标签声明的字段顺序省略。每个数组至少保留最近一条。
 * 有省略时，数组块改写为 {@code {"omitted":N,"items":[...]}}，对象块加 {@code omitted} 字段。
 * 被省略的条目带证据 id 时另列 {@code omittedRefs}；前情块改为说明需要重新查询。</p>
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
     * 被省略条目的证据 id。
     */
    static final String OMITTED_REFS = "omittedRefs";

    /**
     * 前情块的省略说明。
     */
    static final String OMITTED_NOTE = "omittedNote";

    /**
     * 条目上的证据 id。
     */
    private static final String EVIDENCE_ID = "evidenceId";

    /**
     * 序列化块内容。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 块标签。是否前情、可裁字段都由标签声明。
     */
    private final ReactProjection.BlockTag tag;

    /**
     * 块内容：数组或对象。
     */
    private final JsonNode body;

    /**
     * 已省略的条数。
     */
    private int omitted;

    /**
     * 省略条目里最多列出的证据 id 数。
     */
    private final int omittedRefsMax;

    /**
     * 按渲染后的文本计 token。
     */
    private final TokenMeter tokenMeter;

    /**
     * 被省略条目的证据 id，按出现顺序去重。
     */
    private final Set<String> omittedRefs = new LinkedHashSet<>();

    /**
     * @param tag            块标签
     * @param payload        投影 record 或列表
     * @param omittedRefsMax 证据 id 上限
     * @param tokenMeter     token 估算
     */
    DataBlock(ReactProjection.BlockTag tag, Object payload, int omittedRefsMax, TokenMeter tokenMeter) {
        this.tag = tag;
        this.body = JSON.obj2node(payload);
        this.omittedRefsMax = omittedRefsMax;
        this.tokenMeter = tokenMeter;
    }

    /**
     * @return 块标签
     */
    ReactProjection.BlockTag tag() {
        return tag;
    }

    /**
     * @return 已省略的条数
     */
    int omitted() {
        return omitted;
    }

    /**
     * 当前渲染结果的 token 数。裁剪循环用它代替字符长度。
     *
     * @return 带余量的 token 数
     */
    int tokens() {
        return tokenMeter.count(render());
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

        JsonNode removed = items.get(0);
        items.remove(0);
        omitted++;
        if (!tag.prior()) {
            remember(removed);
        }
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
            ObjectNode object;
            if (body instanceof ObjectNode existing) {
                object = existing;
                object.put(OMITTED, omitted);
            } else {
                object = JsonNodeFactory.instance.objectNode();
                object.put(OMITTED, omitted);
                object.set(ITEMS, body);
                out = object;
            }
            if (tag.prior()) {
                object.put(OMITTED_NOTE, ModelHint.PRIOR_OMITTED.text());
            } else if (!omittedRefs.isEmpty()) {
                ArrayNode refs = object.putArray(OMITTED_REFS);
                for (String ref : omittedRefs) {
                    refs.add(ref);
                }
            }
        }

        return render(tag, out);
    }

    /**
     * {@code <tag>{json}</tag>} 一块，末尾换行。预算块和非预算块共用这一处包裹。
     *
     * @param tag  块标签
     * @param body 块内容，序列化为 JSON
     * @return 带标签文本
     */
    static String render(ReactProjection.BlockTag tag, Object body) {
        String code = tag.code();
        return "<" + code + ">" + JSON.obj2str(body) + "</" + code + ">\n";
    }

    /**
     * 记下被省略条目上的证据 id，已满或没有 id 时跳过。
     *
     * @param removed 刚省略的条目
     */
    private void remember(JsonNode removed) {
        if (omittedRefs.size() >= omittedRefsMax || !(removed instanceof ObjectNode object)) {
            return;
        }

        JsonNode id = object.get(EVIDENCE_ID);
        if (Objects.nonNull(id) && id.isString() && Strings.isNotBlank(id.asString())) {
            omittedRefs.add(id.asString());
        }
    }

    /**
     * 还能省略的数组：没有声明字段时取根数组，否则按标签声明的字段顺序取。
     *
     * @return 多于一条的数组；没有时为 {@code null}
     */
    private @Nullable ArrayNode trimmable() {
        if (tag.trimmableFields().isEmpty()) {
            return body instanceof ArrayNode array && array.size() > 1 ? array : null;
        }

        if (!(body instanceof ObjectNode object)) {
            return null;
        }

        for (String field : tag.trimmableFields()) {
            JsonNode value = object.get(field);
            if (value instanceof ArrayNode array && array.size() > 1) {
                return array;
            }
        }

        return null;
    }
}
