package com.g2rain.agent.runtime.engine.tools.builtin;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.Platform;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.OutputContractValidator;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.engine.tools.guard.SourceVerifier;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.PlatformCatalog;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link NodeBuiltinTools#outputSet} 拒绝原因。
 *
 * @author alpha
 * @since 2026/12/10
 */
class NodeBuiltinToolsOutputRejectTest {

    private static final String KEY = "article_id";

    private NodeBuiltinTools tools;

    private ToolContext toolContext;

    private ToolExecutionContext ctx;

    private SourceVerifier sourceVerifier;

    @BeforeEach
    void setUp() {
        RuntimeProperties properties = new RuntimeProperties();
        sourceVerifier = mock(SourceVerifier.class);
        PlatformCatalog catalog = mock(PlatformCatalog.class);
        when(catalog.keys()).thenReturn(Set.of());
        tools = new NodeBuiltinTools(new OutputContractValidator(), mock(EvidenceReader.class), sourceVerifier,
            catalog, properties, new TokenMeter(properties));
        ctx = mock(ToolExecutionContext.class);
        toolContext = ToolExecutionContexts.toSpring(ctx);
    }

    @Test
    void blankKey_rejected() {
        assertReason(() -> tools.outputSet(" ", JsonNodeFactory.instance.stringNode("42"), "EVIDENCE", "e1", null,
            toolContext), ModelHint.ARG_KEY_BLANK.text());
    }

    @Test
    void modelSource_rejected() {
        assertReason(() -> tools.outputSet(KEY, JsonNodeFactory.instance.stringNode("42"), "MODEL", "e1", null,
            toolContext), ModelHint.OUTPUT_MODEL_SOURCE_FORBIDDEN.text("key", KEY));
    }

    @Test
    void missingSourceRef_rejected() {
        assertReason(() -> tools.outputSet(KEY, JsonNodeFactory.instance.stringNode("42"), "EVIDENCE", " ", null,
            toolContext), ModelHint.OUTPUT_SOURCE_REF_MISSING.text("key", KEY));
    }

    @Test
    void missingValue_rejected() {
        assertReason(() -> tools.outputSet(KEY, JsonNodeFactory.instance.nullNode(), "EVIDENCE", "e1", null,
            toolContext), ModelHint.OUTPUT_VALUE_MISSING.text("key", KEY));
    }

    @Test
    void valueMismatch_rejected() {
        Map<String, Sourced<?>> empty = Map.of();
        NodeScope scope = mock(NodeScope.class);
        when(scope.inputs()).thenReturn(empty);
        when(scope.outputs()).thenReturn(empty);
        TurnScope turn = mock(TurnScope.class);
        when(turn.shared()).thenReturn(empty);
        when(turn.sessionShared()).thenReturn(empty);
        when(turn.prior()).thenReturn(Optional.empty());
        Platform platform = mock(Platform.class);
        when(platform.toJson()).thenReturn(JsonNodeFactory.instance.objectNode());
        when(turn.platform()).thenReturn(platform);
        GraphFrame frame = mock(GraphFrame.class);
        when(frame.turn()).thenReturn(turn);
        when(ctx.scope()).thenReturn(scope);
        when(ctx.getFrame()).thenReturn(frame);
        when(sourceVerifier.verify(any(), any(), any(), any())).thenReturn(false);

        assertReason(() -> tools.outputSet(KEY, JsonNodeFactory.instance.stringNode("42"), "EVIDENCE", "e1", "data.id",
            toolContext), ModelHint.OUTPUT_VALUE_MISMATCH.text("key", KEY, "type", "EVIDENCE", "ref", "e1", "path", "data.id"));
    }

    @Test
    void blankSourceType_rejected() {
        assertReason(() -> tools.outputSet(KEY, JsonNodeFactory.instance.stringNode("42"), " ", "e1", null,
            toolContext), ModelHint.ARG_SOURCE_TYPE_BLANK.text());
    }

    @Test
    void unknownSourceType_rejected() {
        assertReason(() -> tools.outputSet(KEY, JsonNodeFactory.instance.stringNode("42"), "NOPE", "e1", null,
            toolContext), ModelHint.ARG_SOURCE_TYPE_UNKNOWN.text("type", "NOPE"));
    }

    private static void assertReason(Executable call, String reason) {
        ToolRejectedException ex = assertThrows(ToolRejectedException.class, call);
        assertEquals(reason, ex.getIndexArgs()[0]);
    }
}
