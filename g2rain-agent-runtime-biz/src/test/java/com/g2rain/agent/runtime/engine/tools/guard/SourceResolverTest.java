package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.state.Platform;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.spec.ArgSpec;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.spec.ValueRef;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link SourceResolver} 入参可信来源判定验收。
 *
 * @author alpha
 * @since 2026/12/10
 */
class SourceResolverTest {

    private final SourceVerifier verifier = mock(SourceVerifier.class);

    private final SourceResolver resolver = new SourceResolver(verifier);

    @Test
    void declaredValueRef_boundVerified_shouldReturnBoundType() {
        when(verifier.verify(any(Source.class), any(), any(), any())).thenReturn(true);
        ArgSpec spec = new ArgSpec();
        spec.setValueRef(new ValueRef(ValueRef.Bag.INPUTS, "title"));
        Map<String, Source> bound = Map.of("title", new Source(SourceType.EVIDENCE, "e1", "$.title"));

        assertEquals(SourceType.EVIDENCE, resolve(spec, "title", text("hello"), bound, mock(ToolExecutionContext.class)));
    }

    @Test
    void declaredValueRef_unverified_shouldBeModel() {
        when(verifier.verify(any(Source.class), any(), any(), any())).thenReturn(false);
        ArgSpec spec = new ArgSpec();
        spec.setValueRef(new ValueRef(ValueRef.Bag.INPUTS, "title"));
        Map<String, Source> bound = Map.of("title", new Source(SourceType.EVIDENCE, "e1", "$.title"));

        assertEquals(SourceType.MODEL, resolve(spec, "title", text("hello"), bound, mock(ToolExecutionContext.class)));
    }

    @Test
    void declaredConstant_boundVerified_shouldReturnContract() {
        when(verifier.verify(any(Source.class), any(), any(), any())).thenReturn(true);
        ArgSpec spec = new ArgSpec();
        spec.setConstant(text("fixed"));
        spec.setSources(List.of(SourceType.CONTRACT));
        Map<String, Source> bound = Map.of("status", new Source(SourceType.CONTRACT, "contract", "status"));

        assertEquals(SourceType.CONTRACT, resolve(spec, "status", text("fixed"), bound, mock(ToolExecutionContext.class)));
    }

    @Test
    void declaredConstant_equalWithoutBound_shouldBeModel() {
        ArgSpec spec = new ArgSpec();
        spec.setConstant(text("fixed"));
        spec.setSources(List.of(SourceType.CONTRACT));

        assertEquals(SourceType.MODEL, resolve(spec, "status", text("fixed"), Map.of(), mock(ToolExecutionContext.class)));
    }

    @Test
    void undeclaredBound_verified_shouldReturnBoundType() {
        when(verifier.verify(any(Source.class), any(), any(), any())).thenReturn(true);
        ArgSpec spec = new ArgSpec();
        spec.setSources(List.of(SourceType.USER));
        Map<String, Source> bound = Map.of("name", new Source(SourceType.USER, "m1", "text"));

        assertEquals(SourceType.USER, resolve(spec, "name", text("Ada"), bound, mock(ToolExecutionContext.class)));
    }

    @Test
    void noMatch_shouldBeModel() {
        ArgSpec spec = new ArgSpec();
        spec.setSources(List.of(SourceType.EVIDENCE));

        assertEquals(SourceType.MODEL, resolve(spec, "id", text("1"), Map.of(), mock(ToolExecutionContext.class)));
    }

    @Test
    void platformValueRef_equalWithoutBound_shouldBeModel() {
        ArgSpec spec = new ArgSpec();
        spec.setValueRef(new ValueRef(ValueRef.Bag.PLATFORM, "organId"));
        spec.setSources(List.of(SourceType.PLATFORM));

        assertEquals(SourceType.MODEL,
            resolve(spec, "organId", text("9"), Map.of(), platformContext("organId", "9")));
    }

    private SourceType resolve(ArgSpec spec, String path, JsonNode value, Map<String, Source> bound,
                               ToolExecutionContext context) {
        ToolInvokeRequest request = mock(ToolInvokeRequest.class);
        when(request.argSources()).thenReturn(bound);
        return resolver.resolve(spec, path, value, JsonNodeFactory.instance.objectNode(), request, context);
    }

    private static ToolExecutionContext platformContext(String key, String value) {
        TurnScope turn = mock(TurnScope.class);
        when(turn.platform()).thenReturn(new Platform(JsonNodeFactory.instance.objectNode().put(key, value)));
        GraphFrame frame = mock(GraphFrame.class);
        when(frame.turn()).thenReturn(turn);
        ToolExecutionContext context = mock(ToolExecutionContext.class);
        when(context.getFrame()).thenReturn(frame);
        return context;
    }

    private static JsonNode text(String value) {
        return JsonNodeFactory.instance.stringNode(value);
    }
}
