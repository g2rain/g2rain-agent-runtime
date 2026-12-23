package com.g2rain.agent.runtime.engine.tools.evidence;

import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link EvidenceView} 的结构摘要：对象、数组、深度与字段上限，以及极深嵌套不栈溢出。
 *
 * @author alpha
 * @since 2026/12/8
 */
class EvidenceViewTest {

    /** 业务数据自带 partial:true、但没有证据 id 与 read 时不算引用。 */
    @Test
    void isRef_requiresPartialEvidenceIdAndRead() {
        ObjectNode business = JsonNodeFactory.instance.objectNode();
        business.put(EvidenceView.PARTIAL, true);
        business.put("name", "x");
        assertThat(EvidenceView.isRef(business)).isFalse();

        ObjectNode ref = EvidenceView.of("e1", "", JsonNodeFactory.instance.stringNode("x"),
            new com.g2rain.agent.runtime.config.RuntimeProperties().getReact());
        assertThat(EvidenceView.isRef(ref)).isTrue();
    }

    @Test
    void nestedObjectListsFields() {
        JsonNode shape = EvidenceView.shape(json("{\"a\":{\"b\":1}}"), 3, 30);

        assertThat(shape.get("a").get("b").asString()).isEqualTo(EvidenceView.TYPE_NUMBER);
    }

    @Test
    void arrayOfObjectsUsesFirstFields() {
        JsonNode shape = EvidenceView.shape(json("[{\"id\":1,\"name\":\"a\"}]"), 3, 30);

        assertThat(shape.asString()).isEqualTo("array(1) of {id, name}");
    }

    @Test
    void arrayOfScalarsUsesTypeName() {
        JsonNode shape = EvidenceView.shape(json("[\"a\",1]"), 3, 30);

        assertThat(shape.asString()).isEqualTo("array(2) of string");
    }

    @Test
    void depthCapWritesTypeName() {
        JsonNode shape = EvidenceView.shape(json("{\"a\":{\"b\":1}}"), 1, 30);

        assertThat(shape.get("a").asString()).isEqualTo(EvidenceView.TYPE_OBJECT);
    }

    @Test
    void fieldCapWritesRemainder() {
        JsonNode shape = EvidenceView.shape(json("{\"a\":1,\"b\":2,\"c\":3}"), 3, 1);

        assertThat(shape.get("a").asString()).isEqualTo(EvidenceView.TYPE_NUMBER);
        assertThat(shape.get(EvidenceView.ELLIPSIS).asString()).isEqualTo("另有 2 个字段");
        assertThat(shape.size()).isEqualTo(2);
    }

    @Test
    void emptyObjectStaysEmpty() {
        JsonNode shape = EvidenceView.shape(json("{}"), 3, 30);

        assertThat(shape.isObject()).isTrue();
        assertThat(shape.isEmpty()).isTrue();
    }

    @Test
    void emptyArrayNamesZero() {
        JsonNode shape = EvidenceView.shape(json("[]"), 3, 30);

        assertThat(shape.asString()).isEqualTo("array(0)");
    }

    @Test
    void tenThousandNestedDoesNotOverflow() {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("n", 1);
        for (int i = 0, depth = 10_000; i < depth; i++) {
            ObjectNode parent = JsonNodeFactory.instance.objectNode();
            parent.set("a", node);
            node = parent;
        }

        JsonNode shape = EvidenceView.shape(node, 10_000, 30);

        assertThat(shape.isObject()).isTrue();
        assertThat(shape.get("a").isObject()).isTrue();
    }

    /**
     * @param text JSON 文本
     * @return 节点
     */
    private static JsonNode json(String text) {
        return JsonCodecFactory.instance().str2node(text);
    }
}
