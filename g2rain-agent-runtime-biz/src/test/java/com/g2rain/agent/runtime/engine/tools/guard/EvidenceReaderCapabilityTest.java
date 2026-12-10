package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.agent.runtime.support.tool.ExternalContent;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link EvidenceReader#upstreamExtracts}：能力工具证据整份投影给下游，外部内容包裹标记。
 *
 * @author alpha
 * @since 2026/11/30
 */
class EvidenceReaderCapabilityTest {

    private static final String WEB_FETCH = "builtin_web_fetch";

    private static final String DATA_QUERY = "builtin_data_query";

    private RuntimeStateFacade stateFacade;

    private EvidenceReader reader;

    private ToolExecutionContext ctx;

    private TurnScope turn;

    @BeforeEach
    void setUp() {
        stateFacade = mock(RuntimeStateFacade.class);
        reader = new EvidenceReader(stateFacade,
            new CapabilityCatalog(List.of(capability(WEB_FETCH, true), capability(DATA_QUERY, false))));
        ctx = mock(ToolExecutionContext.class);
        NodeScope scope = mock(NodeScope.class);
        turn = mock(TurnScope.class);
        TaskGraph graph = mock(TaskGraph.class);
        GraphFrame frame = mock(GraphFrame.class);
        when(ctx.getNodeId()).thenReturn("n2");
        when(ctx.getTaskId()).thenReturn("t1");
        when(ctx.scope()).thenReturn(scope);
        when(ctx.getGraph()).thenReturn(graph);
        when(ctx.getFrame()).thenReturn(frame);
        when(frame.turn()).thenReturn(turn);
        when(graph.upstream("n2")).thenReturn(List.of("n1"));
    }

    @Test
    void externalCapabilityEvidence_isWrappedAsWhole() {
        when(stateFacade.evidenceOf(turn, "n1")).thenReturn(List.of(head("e-web", WEB_FETCH)));
        when(stateFacade.payload(turn, "t1", "e-web")).thenReturn(json("{\"title\":\"示例\",\"content\":\"正文\"}"));

        List<EvidenceReader.EvidenceExtract> extracts = reader.upstreamExtracts(ctx);

        assertThat(extracts).hasSize(1);
        EvidenceReader.EvidenceExtract extract = extracts.getFirst();
        assertThat(extract.tool()).isEqualTo(WEB_FETCH);
        assertThat(extract.key()).isNull();
        assertThat(extract.value().asString())
            .isEqualTo(ExternalContent.wrap(WEB_FETCH, "{\"title\":\"示例\",\"content\":\"正文\"}"));
    }

    @Test
    void internalCapabilityEvidence_keepsPayload() {
        JsonNode payload = json("{\"rows\":[[1]]}");
        when(stateFacade.evidenceOf(turn, "n1")).thenReturn(List.of(head("e-sql", DATA_QUERY)));
        when(stateFacade.payload(turn, "t1", "e-sql")).thenReturn(payload);

        List<EvidenceReader.EvidenceExtract> extracts = reader.upstreamExtracts(ctx);

        assertThat(extracts).singleElement().extracting(EvidenceReader.EvidenceExtract::value).isEqualTo(payload);
    }

    @Test
    void unknownToolWithoutContract_isSkipped() {
        when(stateFacade.evidenceOf(turn, "n1")).thenReturn(List.of(head("e-x", "native_unknown")));

        assertThat(reader.upstreamExtracts(ctx)).isEmpty();
    }

    private static JsonNode json(String text) {
        return JsonCodecFactory.instance().str2node(text);
    }

    private static EvidenceHead head(String evidenceId, String toolName) {
        return new EvidenceHead(evidenceId, toolName, SideEffect.NONE, EvidenceStatus.SUCCESS, null, null, null,
            FailureKind.NONE, null, null, null, null, null, List.of(), null, 1, "trace", null);
    }

    private static Capability capability(String name, boolean external) {
        return new Capability() {
            @Override
            public CapabilitySpec spec() {
                return new CapabilitySpec(name, "示例", "desc", JsonNodeFactory.instance.objectNode(), external,
                    ToolKind.FETCH, "", "");
            }

            @Override
            public CapabilityResult call(CapabilityCall call) {
                return CapabilityResult.success("{}");
            }
        };
    }
}
