package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link ReactProjectionFactory}：单条超限改为引用或 OmittedValue。
 *
 * @author alpha
 * @since 2026/3/23
 */
class ReactProjectionFactoryBoundTest {

    @Test
    void upstream_withinLimit_keepsFull() {
        RuntimeProperties properties = tight();
        ReactProjectionFactory factory = factory(properties);
        JsonNode value = JsonNodeFactory.instance.objectNode().put("id", 1);
        PromptAssembleRequest request = request(List.of(
            new EvidenceReader.EvidenceExtract("n0", "e0", "lookup", "id", "data.id", value)), Map.of());

        ReactProjection.UpstreamEvidenceView item = upstream(factory, request).getFirst();

        assertThat(item.value()).isEqualTo(value);
        assertThat(item.value().path(EvidenceView.PARTIAL).asBoolean(false)).isFalse();
    }

    @Test
    void upstream_overLimit_becomesRefWithPath() {
        RuntimeProperties properties = tight();
        ReactProjectionFactory factory = factory(properties);
        ObjectNode value = JsonNodeFactory.instance.objectNode();
        value.put("body", "x".repeat(400));
        PromptAssembleRequest request = request(List.of(
            new EvidenceReader.EvidenceExtract("n0", "e0", "lookup", "body", "data.body", value)), Map.of());

        ReactProjection.UpstreamEvidenceView item = upstream(factory, request).getFirst();

        assertThat(item.value().get(EvidenceView.PARTIAL).asBoolean()).isTrue();
        assertThat(item.value().get(EvidenceView.EVIDENCE_ID).asString()).isEqualTo("e0");
        assertThat(item.value().get(EvidenceView.PATH).asString()).isEqualTo("data.body");
        assertThat(item.path()).isEqualTo("data.body");
    }

    @Test
    void output_overLimitFromEvidence_becomesRef() {
        RuntimeProperties properties = tight();
        RuntimeStateFacade stateFacade = mock(RuntimeStateFacade.class);
        ReactProjectionFactory factory = new ReactProjectionFactory(mock(PhaseHint.class), properties, stateFacade,
            new CapabilityCatalog(List.of()), new TokenMeter(properties));
        ObjectNode big = JsonNodeFactory.instance.objectNode().put("body", "y".repeat(400));
        TurnScope turn = mock(TurnScope.class);
        when(turn.shared()).thenReturn(Map.of());
        when(turn.sessionShared()).thenReturn(Map.of());
        when(turn.prior()).thenReturn(java.util.Optional.empty());
        when(turn.graph()).thenReturn(new com.g2rain.agent.runtime.domain.graph.TaskGraph());
        NodeScope node = mock(NodeScope.class);
        when(node.turn()).thenReturn(turn);
        when(node.nodeId()).thenReturn("n1");
        when(node.inputs()).thenReturn(Map.of());
        when(node.outputs()).thenReturn(Map.of(
            "payload", new Sourced<>(big, new Source(SourceType.EVIDENCE, "e9", "data.payload"), false)));
        when(node.state()).thenReturn(Map.of());
        when(node.evidence()).thenReturn(List.of());
        when(node.note(org.mockito.ArgumentMatchers.any())).thenReturn(null);

        PromptAssembleRequest request = new PromptAssembleRequest(List.of(), List.of(), node, "n1", List.of(),
            null, null, null, null, null, null, null, null, false, List.of(), null, null);

        ReactProjection.OutputSchemaView output = (ReactProjection.OutputSchemaView) factory.blocks(request).stream()
            .filter(block -> block.tag() == ReactProjection.BlockTag.OUTPUT_SCHEMA)
            .map(ReactProjection.TaggedBlock::payload)
            .findFirst()
            .orElseThrow();
        JsonNode value = output.written().getFirst().value();
        assertThat(value.get(EvidenceView.PARTIAL).asBoolean()).isTrue();
        assertThat(value.get(EvidenceView.EVIDENCE_ID).asString()).isEqualTo("e9");
        assertThat(value.get(EvidenceView.PATH).asString()).isEqualTo("data.payload");
    }

    @Test
    void output_overLimitNotEvidence_becomesOmitted() {
        RuntimeProperties properties = tight();
        RuntimeStateFacade stateFacade = mock(RuntimeStateFacade.class);
        ReactProjectionFactory factory = new ReactProjectionFactory(mock(PhaseHint.class), properties, stateFacade,
            new CapabilityCatalog(List.of()), new TokenMeter(properties));
        ObjectNode big = JsonNodeFactory.instance.objectNode().put("body", "z".repeat(400));
        TurnScope turn = mock(TurnScope.class);
        when(turn.shared()).thenReturn(Map.of());
        when(turn.sessionShared()).thenReturn(Map.of());
        when(turn.prior()).thenReturn(java.util.Optional.empty());
        when(turn.graph()).thenReturn(new com.g2rain.agent.runtime.domain.graph.TaskGraph());
        NodeScope node = mock(NodeScope.class);
        when(node.turn()).thenReturn(turn);
        when(node.nodeId()).thenReturn("n1");
        when(node.inputs()).thenReturn(Map.of());
        when(node.outputs()).thenReturn(Map.of(
            "payload", new Sourced<>(big, new Source(SourceType.MODEL, "m1", ""), false)));
        when(node.state()).thenReturn(Map.of());
        when(node.evidence()).thenReturn(List.of());
        when(node.note(org.mockito.ArgumentMatchers.any())).thenReturn(null);

        PromptAssembleRequest request = new PromptAssembleRequest(List.of(), List.of(), node, "n1", List.of(),
            null, null, null, null, null, null, null, null, false, List.of(), null, null);

        ReactProjection.OutputSchemaView output = (ReactProjection.OutputSchemaView) factory.blocks(request).stream()
            .filter(block -> block.tag() == ReactProjection.BlockTag.OUTPUT_SCHEMA)
            .map(ReactProjection.TaggedBlock::payload)
            .findFirst()
            .orElseThrow();
        JsonNode value = output.written().getFirst().value();
        assertThat(value.get("omitted").asBoolean()).isTrue();
        assertThat(value.has(EvidenceView.PARTIAL)).isFalse();
    }

    private static List<ReactProjection.UpstreamEvidenceView> upstream(ReactProjectionFactory factory,
                                                                       PromptAssembleRequest request) {
        return (List<ReactProjection.UpstreamEvidenceView>) factory.blocks(request).stream()
            .filter(block -> block.tag() == ReactProjection.BlockTag.UPSTREAM_EVIDENCE)
            .map(ReactProjection.TaggedBlock::payload)
            .findFirst()
            .orElseThrow();
    }

    private static PromptAssembleRequest request(List<EvidenceReader.EvidenceExtract> upstream,
                                                 Map<String, Sourced<?>> outputs) {
        RuntimeProperties properties = tight();
        TurnScope turn = mock(TurnScope.class);
        when(turn.shared()).thenReturn(Map.of());
        when(turn.sessionShared()).thenReturn(Map.of());
        when(turn.prior()).thenReturn(java.util.Optional.empty());
        when(turn.graph()).thenReturn(new com.g2rain.agent.runtime.domain.graph.TaskGraph());
        NodeScope node = mock(NodeScope.class);
        when(node.turn()).thenReturn(turn);
        when(node.nodeId()).thenReturn("n1");
        when(node.inputs()).thenReturn(Map.of());
        when(node.outputs()).thenReturn(outputs);
        when(node.state()).thenReturn(Map.of());
        when(node.evidence()).thenReturn(List.of());
        when(node.note(org.mockito.ArgumentMatchers.any())).thenReturn(null);
        return new PromptAssembleRequest(List.of(), List.of(), node, "n1", List.of(),
            null, null, null, null, null, null, null, null, false, upstream, null, null);
    }

    private static ReactProjectionFactory factory(RuntimeProperties properties) {
        return new ReactProjectionFactory(mock(PhaseHint.class), properties, mock(RuntimeStateFacade.class),
            new CapabilityCatalog(List.of()), new TokenMeter(properties));
    }

    private static RuntimeProperties tight() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getCapacity().setContextWindowTokens(100);
        properties.getCapacity().setEstimateMargin(0);
        properties.getReact().setItemMaxRatio(0.15);
        return properties;
    }
}
