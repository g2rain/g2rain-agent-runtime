package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DataBlock}：按标签声明换引用或省略条目。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DataBlockTest {

    private final RuntimeProperties properties = properties();

    private final TokenMeter tokenMeter = new TokenMeter(properties);

    /** 数组删最早一条后 token 下降，并记下证据 id；只剩一条时不再删。 */
    @Test
    void array_trimsOldestByTokens() {
        DataBlock block = block(ReactProjection.BlockTag.EVIDENCE_DIGEST, List.of(
            Map.of("evidenceId", "e1", "v", "a".repeat(80)),
            Map.of("evidenceId", "e2", "v", "b".repeat(80))
        ));
        int before = block.tokens();

        assertThat(block.omitEntry()).isTrue();

        assertThat(block.tokens()).isLessThan(before);
        assertThat(block.omitted()).isEqualTo(1);
        assertThat(block.render()).contains("\"omitted\":1").contains("e1");
        assertThat(block.omitEntry()).isFalse();
    }

    /** 前情块只改说明，不列证据 id。 */
    @Test
    void prior_noteWithoutRefs() {
        DataBlock block = block(ReactProjection.BlockTag.PRIOR, Map.of("tasks", List.of("old", "new")));

        assertThat(block.omitEntry()).isTrue();

        String text = block.render();
        assertThat(text).contains(ModelHint.PRIOR_OMITTED.text()).doesNotContain("omittedRefs");
    }

    /** 对象按标签声明的字段顺序裁，不按 JSON 里字段的出现顺序。 */
    @Test
    void object_trimsDeclaredField() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("session", List.of("c", "d"));
        payload.put("task", List.of("a", "b"));
        DataBlock block = block(ReactProjection.BlockTag.SHARED, payload);

        assertThat(block.omitEntry()).isTrue();

        String text = block.render();
        assertThat(text).contains("\"task\":[\"b\"]").contains("\"session\":[\"c\",\"d\"]");
    }

    /** 业务数据自带 partial:true、但没有证据 id 与 read 时，不会被当成引用。 */
    @Test
    void businessPartial_notTreatedAsRef() {
        ObjectNode business = JsonNodeFactory.instance.objectNode();
        business.put(EvidenceView.PARTIAL, true);
        business.put("name", "x".repeat(2000));
        List<ObjectNode> items = List.of(
            upstream("e-new", "path.new", "n".repeat(2000)),
            upstreamValue("e-old", "path.old", business)
        );
        DataBlock block = block(ReactProjection.BlockTag.UPSTREAM_EVIDENCE, items);

        assertThat(block.replaceWithRef()).isTrue();
        String text = block.render();
        assertThat(text).contains(EvidenceView.READ).contains("e-old");
    }

    /** 上游证据超预算时先从末尾换引用，第一条保留全文。 */
    @Test
    void upstream_replacesFromEndKeepsFirstFull() {
        List<ObjectNode> items = List.of(
            upstream("e-new", "path.new", "n".repeat(2000)),
            upstream("e-mid", "path.mid", "m".repeat(2000)),
            upstream("e-old", "path.old", "o".repeat(2000))
        );
        DataBlock block = block(ReactProjection.BlockTag.UPSTREAM_EVIDENCE, items);

        assertThat(block.replaceWithRef()).isTrue();
        String text = block.render();
        assertThat(text).contains("\"evidenceId\":\"e-new\"").contains("\"nnnn");
        assertThat(text).contains("\"partial\":true").contains("e-old");
        // 第一条仍是全文，不是引用
        assertThat(text.indexOf("\"nnnn")).isLessThan(text.indexOf("\"partial\":true"));
    }

    /** 上游换完引用仍超时从末尾省略，至少保留第一条。 */
    @Test
    void upstream_omitsFromEndAfterRefs() {
        List<ObjectNode> items = new ArrayList<>();
        items.add(upstream("e1", "p1", "a".repeat(2000)));
        items.add(upstream("e2", "p2", "b".repeat(2000)));
        items.add(upstream("e3", "p3", "c".repeat(2000)));
        DataBlock block = block(ReactProjection.BlockTag.UPSTREAM_EVIDENCE, items);
        while (block.replaceWithRef()) {
            // 尽量先换成引用
        }

        assertThat(block.omitEntry()).isTrue();
        assertThat(block.omitted()).isEqualTo(1);
        String text = block.render();
        assertThat(text).contains("e1").contains("omitted").doesNotContain("\"evidenceId\":\"e3\"");
    }

    /** 其他块仍从最早的开始省略。 */
    @Test
    void otherBlocks_stillOmitFromStart() {
        DataBlock block = block(ReactProjection.BlockTag.DEPENDENCY_OUTPUTS, List.of(
            Map.of("name", "old", "v", "a"),
            Map.of("name", "new", "v", "b")
        ));

        assertThat(block.omitEntry()).isTrue();
        assertThat(block.render()).contains("\"name\":\"new\"").doesNotContain("\"name\":\"old\"");
    }

    private DataBlock block(ReactProjection.BlockTag tag, Object payload) {
        return new DataBlock(tag, payload, 8, tokenMeter, properties.getReact());
    }

    private static ObjectNode upstream(String evidenceId, String path, String value) {
        ObjectNode item = JsonNodeFactory.instance.objectNode();
        item.put("nodeId", "n0");
        item.put(EvidenceView.EVIDENCE_ID, evidenceId);
        item.put("tool", "lookup");
        item.put(EvidenceView.PATH, path);
        item.put("value", value);
        return item;
    }

    private static ObjectNode upstreamValue(String evidenceId, String path, ObjectNode value) {
        ObjectNode item = JsonNodeFactory.instance.objectNode();
        item.put("nodeId", "n0");
        item.put(EvidenceView.EVIDENCE_ID, evidenceId);
        item.put("tool", "lookup");
        item.put(EvidenceView.PATH, path);
        item.set("value", value);
        return item;
    }

    private static RuntimeProperties properties() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getCapacity().setEstimateMargin(0);
        return properties;
    }
}
