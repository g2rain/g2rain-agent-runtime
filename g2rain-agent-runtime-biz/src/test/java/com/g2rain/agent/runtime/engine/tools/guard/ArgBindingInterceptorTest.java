package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.spec.ArgSpec;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link ArgBindingInterceptor} 数组模板展开测试。
 *
 * @author alpha
 * @since 2026/11/16
 */
class ArgBindingInterceptorTest {

    private static final JsonNode INPUTS = JsonCodecFactory.instance()
        .str2node("{\"items\":[{\"tags\":[\"a\",\"b\",\"c\"]},{\"tags\":[\"d\"]}]}");

    private static final JsonNode EVIDENCE_ROOT = JsonCodecFactory.instance()
        .str2node("{\"order_lines\":[{\"goodsName\":\"餐饮\",\"amount\":113},{\"goodsName\":\"住宿\",\"amount\":300}]}");

    @Test
    void concretePaths_shouldExpandNestedArraysByEachItemLength() {
        List<ArgBindingInterceptor.PathPair> pairs = ArgBindingInterceptor.concretePaths(
            "items[].tags[]", "articles[].tagIds[]", INPUTS);

        assertEquals(List.of(
            new ArgBindingInterceptor.PathPair("items[0].tags[0]", "articles[0].tagIds[0]"),
            new ArgBindingInterceptor.PathPair("items[0].tags[1]", "articles[0].tagIds[1]"),
            new ArgBindingInterceptor.PathPair("items[0].tags[2]", "articles[0].tagIds[2]"),
            new ArgBindingInterceptor.PathPair("items[1].tags[0]", "articles[1].tagIds[0]")
        ), pairs);
    }

    @Test
    void concretePaths_shouldDropPairsWhenTargetHasMoreWildcards() {
        List<ArgBindingInterceptor.PathPair> pairs = ArgBindingInterceptor.concretePaths(
            "items[].tags", "articles[].tagIds[]", INPUTS);

        assertEquals(List.of(), pairs);
    }

    @Test
    void concretePaths_shouldAlignEvidenceRowsByIndex() {
        List<ArgBindingInterceptor.PathPair> pairs = ArgBindingInterceptor.concretePaths(
            "order_lines[].goodsName", "invoiceDetailList[].goodsName", EVIDENCE_ROOT);

        assertEquals(List.of(
            new ArgBindingInterceptor.PathPair("order_lines[0].goodsName", "invoiceDetailList[0].goodsName"),
            new ArgBindingInterceptor.PathPair("order_lines[1].goodsName", "invoiceDetailList[1].goodsName")
        ), pairs);
    }

    @Test
    void concretePaths_shouldExpandWildcardAfterConcreteIndex() {
        JsonNode root = JsonCodecFactory.instance()
            .str2node("{\"a\":[{\"items\":[{\"id\":\"x\"},{\"id\":\"y\"}]}]}");
        List<ArgBindingInterceptor.PathPair> pairs = ArgBindingInterceptor.concretePaths(
            "a[0].items[].id", "rows[].id", root);

        assertEquals(List.of(
            new ArgBindingInterceptor.PathPair("a[0].items[0].id", "rows[0].id"),
            new ArgBindingInterceptor.PathPair("a[0].items[1].id", "rows[1].id")
        ), pairs);
    }

    /**
     * 通配常量展开到已有数组元素，不写入 {@code items[]} 键。
     */
    @Test
    void constantWildcard_shouldWriteConcretePaths() {
        ArgSpec arg = new ArgSpec();
        arg.setConstant(JsonNodeFactory.instance.stringNode("ON"));
        ToolSpec spec = new ToolSpec();
        spec.getArgs().put("items[].status", arg);

        ObjectNode args = (ObjectNode) JsonCodecFactory.instance().str2node("{\"items\":[{},{}]}");
        ToolExecutionContext context = mock(ToolExecutionContext.class);
        when(context.approvedWrite()).thenReturn(false);
        ToolInvokeRequest request = mock(ToolInvokeRequest.class);
        when(request.toolCallback()).thenReturn(mock(ToolCallback.class));
        when(request.context()).thenReturn(context);
        when(request.contract()).thenReturn(spec);
        when(request.args()).thenReturn(args);
        when(request.toolName()).thenReturn("save");
        when(request.working(any())).thenReturn(JsonNodeFactory.instance.objectNode());
        Map<String, Source> sources = new LinkedHashMap<>();
        doAnswer(invocation -> {
            sources.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(request).argSource(anyString(), any());

        assertTrue(new ArgBindingInterceptor(mock(EvidenceReader.class)).before(request).isEmpty());
        assertEquals("ON", args.get("items").get(0).get("status").asString());
        assertEquals("ON", args.get("items").get(1).get("status").asString());
        assertFalse(args.has("items[]"));
        assertEquals(SourceType.CONTRACT, sources.get("items[0].status").type());
        assertEquals(SourceType.CONTRACT, sources.get("items[1].status").type());
    }
}
