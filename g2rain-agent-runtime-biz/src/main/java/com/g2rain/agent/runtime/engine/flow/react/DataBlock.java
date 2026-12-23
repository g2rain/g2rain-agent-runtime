package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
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
 * 计入预算的数据块：超出 token 预算时按标签声明处理——可先把条目换成证据引用，再省略条目。
 *
 * <p>块内容为数组时在数组上处理；为对象时按标签声明的字段顺序处理。每个数组至少保留一条。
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
     * 条目上的路径。
     */
    private static final String PATH = "path";

    /**
     * 条目上的值。
     */
    private static final String VALUE = "value";

    /**
     * 序列化块内容。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 块标签。是否前情、可裁字段、省略方向都由标签声明。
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
     * 引用结构配置；先换引用时用。
     */
    private final RuntimeProperties.React react;

    /**
     * 被省略条目的证据 id，按出现顺序去重。
     */
    private final Set<String> omittedRefs = new LinkedHashSet<>();

    /**
     * 上一次缩减造成的 token 差值（新 − 旧）；未缩减时为 0。
     */
    private int lastDelta;

    /**
     * @param tag            块标签
     * @param payload        投影 record 或列表
     * @param omittedRefsMax 证据 id 上限
     * @param tokenMeter     token 估算
     * @param react          引用结构配置
     */
    DataBlock(ReactProjection.BlockTag tag, Object payload, int omittedRefsMax, TokenMeter tokenMeter,
              RuntimeProperties.React react) {
        this.tag = tag;
        this.body = JSON.obj2node(payload);
        this.omittedRefsMax = omittedRefsMax;
        this.tokenMeter = tokenMeter;
        this.react = react;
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
     * @return 上一次缩减的 token 差值
     */
    int lastDelta() {
        return lastDelta;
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
     * 标签声明可先换引用时：从末尾往前把一条 value 换成证据引用；第一条保留全文。
     *
     * @return 换成功为 {@code true}；没有可换的为 {@code false}
     */
    boolean replaceWithRef() {
        lastDelta = 0;
        if (!tag.refBeforeOmit()) {
            return false;
        }

        ArrayNode items = array();
        if (Objects.isNull(items) || items.size() <= 1) {
            return false;
        }

        // 末尾是最远、最旧的；下标 0 是最近的，保留全文
        for (int i = items.size() - 1; i >= 1; i--) {
            JsonNode entry = items.get(i);
            if (!(entry instanceof ObjectNode object)) {
                continue;
            }
            JsonNode value = object.get(VALUE);
            if (Objects.isNull(value) || EvidenceView.isRef(value)) {
                continue;
            }
            JsonNode id = object.get(EVIDENCE_ID);
            if (Objects.isNull(id) || !id.isString() || Strings.isBlank(id.asString())) {
                continue;
            }
            JsonNode pathNode = object.get(PATH);
            String path = Objects.nonNull(pathNode) && pathNode.isString() ? pathNode.asString() : "";
            ObjectNode ref = EvidenceView.of(id.asString(), path, value, react);
            int before = tokenMeter.count(value);
            int after = tokenMeter.count(ref);
            // 换成引用后并不更短则跳过
            if (after >= before) {
                continue;
            }
            object.set(VALUE, ref);
            lastDelta = after - before;
            return true;
        }
        return false;
    }

    /**
     * 按标签声明的方向省略一条；每个数组至少保留一条。
     *
     * @return 省略成功为 {@code true}；每个数组都只剩一条时为 {@code false}
     */
    boolean omitEntry() {
        lastDelta = 0;
        ArrayNode items = array();
        if (Objects.isNull(items) || items.size() <= 1) {
            return false;
        }

        int index = tag.trimFromEnd() ? items.size() - 1 : 0;
        JsonNode removed = items.get(index);
        int before = tokenMeter.count(removed);
        items.remove(index);
        omitted++;
        if (!tag.prior()) {
            remember(removed);
        }
        lastDelta = -before;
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
     * 当前可处理的数组：没有声明字段时取根数组，否则按标签声明的字段顺序取。
     *
     * @return 可处理的数组；没有时为 {@code null}
     */
    private @Nullable ArrayNode array() {
        if (tag.trimmableFields().isEmpty()) {
            return body instanceof ArrayNode array ? array : null;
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
