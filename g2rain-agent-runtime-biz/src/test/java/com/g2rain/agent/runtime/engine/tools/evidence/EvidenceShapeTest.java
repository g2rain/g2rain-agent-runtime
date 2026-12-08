package com.g2rain.agent.runtime.engine.tools.evidence;

import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link EvidenceShape}：对象、数组、深度与字段上限，以及极深嵌套不栈溢出。
 *
 * @author alpha
 * @since 2026/12/8
 */
class EvidenceShapeTest {

    @Test
    void nestedObjectListsFields() {
        JsonNode shape = EvidenceShape.of(json("{\"a\":{\"b\":1}}"), 3, 30);

        assertThat(shape.get("a").get("b").asString()).isEqualTo(EvidenceShape.TYPE_NUMBER);
    }

    @Test
    void arrayOfObjectsUsesFirstFields() {
        JsonNode shape = EvidenceShape.of(json("[{\"id\":1,\"name\":\"a\"}]"), 3, 30);

        assertThat(shape.asString()).isEqualTo("array(1) of {id, name}");
    }

    @Test
    void arrayOfScalarsUsesTypeName() {
        JsonNode shape = EvidenceShape.of(json("[\"a\",1]"), 3, 30);

        assertThat(shape.asString()).isEqualTo("array(2) of string");
    }

    @Test
    void depthCapWritesTypeName() {
        JsonNode shape = EvidenceShape.of(json("{\"a\":{\"b\":1}}"), 1, 30);

        assertThat(shape.get("a").asString()).isEqualTo(EvidenceShape.TYPE_OBJECT);
    }

    @Test
    void fieldCapWritesRemainder() {
        JsonNode shape = EvidenceShape.of(json("{\"a\":1,\"b\":2,\"c\":3}"), 3, 1);

        assertThat(shape.get("a").asString()).isEqualTo(EvidenceShape.TYPE_NUMBER);
        assertThat(shape.get(EvidenceShape.MORE).asString()).isEqualTo("另有 2 个字段");
        assertThat(shape.size()).isEqualTo(2);
    }

    @Test
    void emptyObjectStaysEmpty() {
        JsonNode shape = EvidenceShape.of(json("{}"), 3, 30);

        assertThat(shape.isObject()).isTrue();
        assertThat(shape.isEmpty()).isTrue();
    }

    @Test
    void emptyArrayNamesZero() {
        JsonNode shape = EvidenceShape.of(json("[]"), 3, 30);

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

        JsonNode shape = EvidenceShape.of(node, 10_000, 30);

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
