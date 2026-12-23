package com.g2rain.agent.runtime.engine.tools.builtin;

import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.OutputContractValidator;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.engine.tools.guard.SourceVerifier;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.agent.runtime.support.PlatformCatalog;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.agent.runtime.support.tool.ExternalContent;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NodeBuiltinTools#evidenceRead} 范围用例 E1～E5。
 *
 * @author alpha
 * @since 2026/11/22
 */
class NodeBuiltinToolsEvidenceTest {

    private static final String WEB_FETCH = "builtin_web_fetch";

    private RuntimeStateFacade stateFacade;

    private EvidenceReader evidenceReader;

    private NodeBuiltinTools tools;

    private ToolContext toolContext;

    private ToolExecutionContext ctx;

    private NodeScope scope;

    private TurnScope turn;

    private TaskGraph graph;

    @BeforeEach
    void setUp() {
        stateFacade = mock(RuntimeStateFacade.class);
        evidenceReader = new EvidenceReader(stateFacade, catalog(List.of()));
        RuntimeProperties properties = new RuntimeProperties();
        tools = new NodeBuiltinTools(mock(OutputContractValidator.class), evidenceReader,
            mock(SourceVerifier.class), mock(PlatformCatalog.class), properties, new TokenMeter(properties));
        ctx = mock(ToolExecutionContext.class);
        scope = mock(NodeScope.class);
        turn = mock(TurnScope.class);
        graph = mock(TaskGraph.class);
        GraphFrame frame = mock(GraphFrame.class);
        when(ctx.getNodeId()).thenReturn("n1");
        when(ctx.getTaskId()).thenReturn("t1");
        when(ctx.scope()).thenReturn(scope);
        when(ctx.getGraph()).thenReturn(graph);
        when(ctx.getFrame()).thenReturn(frame);
        when(frame.turn()).thenReturn(turn);
        when(graph.upstream("n1")).thenReturn(List.of("n0"));
        toolContext = ToolExecutionContexts.toSpring(ctx);
    }

    /** E1：本节点证据 → 返回报文。 */
    @Test
    void e1_evidenceGet_local_returnsPayload() {
        when(scope.evidence()).thenReturn(List.of(head("e-local", EvidenceStatus.SUCCESS)));
        JsonNode payload = JsonCodecFactory.instance().str2node("{\"ok\":true}");
        when(stateFacade.payload(turn, "t1", "e-local")).thenReturn(payload);

        assertThat(tools.evidenceRead("e-local", null, null, null, null, toolContext).get(EvidenceView.VALUE)).isEqualTo(payload);
        verify(stateFacade).payload(turn, "t1", "e-local");
    }

    /** E2：上游节点证据 → 返回报文。 */
    @Test
    void e2_evidenceGet_upstream_returnsPayload() {
        when(scope.evidence()).thenReturn(List.of());
        when(stateFacade.evidenceOf(turn, "n0")).thenReturn(List.of(head("e-up", EvidenceStatus.SUCCESS)));
        JsonNode payload = JsonCodecFactory.instance().str2node("{\"from\":\"up\"}");
        when(stateFacade.payload(turn, "t1", "e-up")).thenReturn(payload);

        assertThat(tools.evidenceRead("e-up", null, null, null, null, toolContext).get(EvidenceView.VALUE)).isEqualTo(payload);
    }

    /** E3：兄弟节点证据 → 拒绝，不读 payload。 */
    @Test
    void e3_evidenceGet_sibling_rejectsWithoutPayload() {
        when(scope.evidence()).thenReturn(List.of());
        when(stateFacade.evidenceOf(turn, "n0")).thenReturn(List.of());

        assertThatThrownBy(() -> tools.evidenceRead("e-sibling", null, null, null, null, toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).error())
            .isEqualTo(RuntimeErrorCode.EVIDENCE_PATH_INVALID);
        verify(stateFacade, never()).payload(any(), any(), any());
    }

    /** E4：不属于本任务的 id → 同 E3。 */
    @Test
    void e4_evidenceGet_foreignId_rejectsWithoutPayload() {
        when(scope.evidence()).thenReturn(List.of(head("e-local", EvidenceStatus.SUCCESS)));
        when(stateFacade.evidenceOf(turn, "n0")).thenReturn(List.of());

        assertThatThrownBy(() -> tools.evidenceRead("e-other-task", null, null, null, null, toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).error())
            .isEqualTo(RuntimeErrorCode.EVIDENCE_PATH_INVALID);
        verify(stateFacade, never()).payload(any(), any(), eq("e-other-task"));
    }

    /** E5：本节点失败状态证据 → 仍可读。 */
    @Test
    void e5_evidenceGet_localFailed_returnsPayload() {
        when(scope.evidence()).thenReturn(List.of(head("e-fail", EvidenceStatus.FAILED)));
        JsonNode payload = JsonCodecFactory.instance().str2node("{\"err\":1}");
        when(stateFacade.payload(turn, "t1", "e-fail")).thenReturn(payload);

        assertThat(tools.evidenceRead("e-fail", null, null, null, null, toolContext).get(EvidenceView.VALUE)).isEqualTo(payload);
    }

    /** E6：外部能力工具的证据 → 包裹外部内容标记。 */
    @Test
    void e6_evidenceGet_externalCapability_wrapsPayload() {
        EvidenceReader reader = new EvidenceReader(stateFacade, catalog(List.of(webFetch())));
        RuntimeProperties properties = new RuntimeProperties();
        NodeBuiltinTools external = new NodeBuiltinTools(mock(OutputContractValidator.class), reader,
            mock(SourceVerifier.class), mock(PlatformCatalog.class), properties, new TokenMeter(properties));
        when(scope.evidence()).thenReturn(List.of(head("e-web", WEB_FETCH, EvidenceStatus.SUCCESS)));
        JsonNode payload = JsonCodecFactory.instance().str2node("{\"title\":\"示例\"}");
        when(stateFacade.payload(turn, "t1", "e-web")).thenReturn(payload);

        JsonNode body = external.evidenceRead("e-web", null, null, null, null, toolContext);
        assertThat(body.get(EvidenceView.VALUE).asString()).isEqualTo(ExternalContent.wrap(WEB_FETCH, "{\"title\":\"示例\"}"));
    }

    /** 外部内容按路径读取时，返回值仍带外部内容标记。 */
    @Test
    void externalPathRead_wrapsValue() {
        NodeBuiltinTools external = externalTools();
        when(scope.evidence()).thenReturn(List.of(head("e-web", WEB_FETCH, EvidenceStatus.SUCCESS)));
        when(stateFacade.payload(turn, "t1", "e-web"))
            .thenReturn(JsonCodecFactory.instance().str2node("{\"title\":\"示例\"}"));

        JsonNode body = external.evidenceRead("e-web", "title", null, null, null, toolContext);
        assertThat(body.get(EvidenceView.VALUE).asString()).isEqualTo(ExternalContent.wrap(WEB_FETCH, "示例"));
    }

    /** 外部内容分段读取时，每一段都带外部内容标记。 */
    @Test
    void externalSegmentedRead_wrapsValue() {
        NodeBuiltinTools external = externalTools();
        when(scope.evidence()).thenReturn(List.of(head("e-web", WEB_FETCH, EvidenceStatus.SUCCESS)));
        when(stateFacade.payload(turn, "t1", "e-web")).thenReturn(JsonNodeFactory.instance.stringNode("abcdefghij"));

        JsonNode body = external.evidenceRead("e-web", null, 0, 4, null, toolContext);
        assertThat(body.get(EvidenceView.VALUE).asString()).isEqualTo(ExternalContent.wrap(WEB_FETCH, "abcd"));
        assertThat(body.get(EvidenceView.NEXT).asInt()).isEqualTo(4);
    }

    /** 外部内容关键词检索时，命中摘要带外部内容标记。 */
    @Test
    void externalKeywordSearch_wrapsHitText() {
        NodeBuiltinTools external = externalTools();
        when(scope.evidence()).thenReturn(List.of(head("e-web", WEB_FETCH, EvidenceStatus.SUCCESS)));
        when(stateFacade.payload(turn, "t1", "e-web"))
            .thenReturn(JsonCodecFactory.instance().str2node("{\"title\":\"示例标题\"}"));

        JsonNode body = external.evidenceRead("e-web", null, null, null, "示例", toolContext);
        String hit = body.get(EvidenceView.ITEMS).get(0).get(EvidenceView.TEXT).asString();
        assertThat(hit).isEqualTo(ExternalContent.wrap(WEB_FETCH, "示例标题"));
    }

    /**
     * @return 外部能力证据使用的回读工具
     */
    private NodeBuiltinTools externalTools() {
        EvidenceReader reader = new EvidenceReader(stateFacade, catalog(List.of(webFetch())));
        RuntimeProperties properties = new RuntimeProperties();
        return new NodeBuiltinTools(mock(OutputContractValidator.class), reader,
            mock(SourceVerifier.class), mock(PlatformCatalog.class), properties, new TokenMeter(properties));
    }

    private static EvidenceHead head(String evidenceId, EvidenceStatus status) {
        return head(evidenceId, "tool", status);
    }

    private static EvidenceHead head(String evidenceId, String toolName, EvidenceStatus status) {
        return new EvidenceHead(evidenceId, toolName, SideEffect.NONE, status, null, null, null, FailureKind.NONE,
            null, null, null, null, null, List.of(), null, 1, "trace", null);
    }

    /**
     * 结果属于外部内容的示例能力。
     *
     * @return 能力
     */
    private static Capability webFetch() {
        return new Capability() {
            @Override
            public CapabilitySpec spec() {
                return new CapabilitySpec(WEB_FETCH, "读取网页", "desc", JsonNodeFactory.instance.objectNode(),
                    true, ToolKind.FETCH, "", "");
            }

            @Override
            public CapabilityResult call(CapabilityCall call) {
                return CapabilityResult.success("{}");
            }
        };
    }

    private static CapabilityCatalog catalog(List<Capability> capabilities) {
        return new CapabilityCatalog(capabilities);
    }
}
