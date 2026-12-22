package com.g2rain.agent.runtime.engine.tools.evidence;

import com.g2rain.agent.runtime.config.RuntimeProperties;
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
import com.g2rain.agent.runtime.engine.tools.builtin.NodeBuiltinTools;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.engine.tools.guard.SourceVerifier;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.support.PlatformCatalog;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NodeBuiltinTools#evidenceRead}：整份、路径、分页与拒绝。
 *
 * @author alpha
 * @since 2026/12/8
 */
class EvidenceReadTest {

    private RuntimeStateFacade stateFacade;

    private RuntimeProperties properties;

    private NodeBuiltinTools tools;

    private NodeScope scope;

    private TurnScope turn;

    private ToolContext toolContext;

    private ToolExecutionContext ctx;

    @BeforeEach
    void setUp() {
        stateFacade = mock(RuntimeStateFacade.class);
        properties = new RuntimeProperties();
        EvidenceReader reader = new EvidenceReader(stateFacade, new CapabilityCatalog(List.of()));
        tools = new NodeBuiltinTools(mock(OutputContractValidator.class), reader, mock(SourceVerifier.class),
            mock(PlatformCatalog.class), properties, new TokenMeter(properties));
        ctx = mock(ToolExecutionContext.class);
        scope = mock(NodeScope.class);
        turn = mock(TurnScope.class);
        TaskGraph graph = mock(TaskGraph.class);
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

    @Test
    void wholeDocumentReturnsValue() {
        JsonNode payload = json("{\"ok\":true}");
        stub("e1", payload);

        JsonNode page = tools.evidenceRead("e1", null, null, null, toolContext);

        assertThat(page.get(EvidenceView.PATH).asString()).isEmpty();
        assertThat(page.get(EvidenceView.VALUE)).isEqualTo(payload);
        verify(ctx).recap(ModelHint.EVIDENCE_READ_VALUE_MARK.text(
            "evidenceId", "e1",
            "path", ModelHint.EVIDENCE_READ_WHOLE.text()));
    }

    @Test
    void objectPathReturnsSubtree() {
        stub("e1", json("{\"data\":{\"id\":1}}"));

        JsonNode page = tools.evidenceRead("e1", "data", null, null, toolContext);

        assertThat(page.get(EvidenceView.PATH).asString()).isEqualTo("data");
        assertThat(page.get(EvidenceView.VALUE)).isEqualTo(json("{\"id\":1}"));
    }

    @Test
    void arrayFirstPage() {
        stub("e1", numbers(5));

        JsonNode page = tools.evidenceRead("e1", null, null, 2, toolContext);

        assertThat(page.get(EvidenceView.TOTAL).asInt()).isEqualTo(5);
        assertThat(page.get(EvidenceView.OFFSET).asInt()).isZero();
        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(2);
        assertThat(page.get(EvidenceView.ITEMS).get(0).asInt()).isZero();
        assertThat(page.get(EvidenceView.NEXT).asInt()).isEqualTo(2);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isTrue();
    }

    @Test
    void arrayLastPage() {
        stub("e1", numbers(5));

        JsonNode page = tools.evidenceRead("e1", null, 4, 2, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(1);
        assertThat(page.get(EvidenceView.ITEMS).get(0).asInt()).isEqualTo(4);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isFalse();
        assertThat(page.get(EvidenceView.NEXT).isNull()).isTrue();
    }

    @Test
    void offsetOutOfRangeRejected() {
        stub("e1", numbers(5));

        assertThatThrownBy(() -> tools.evidenceRead("e1", null, 6, 2, toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .satisfies(error -> {
                ToolRejectedException ex = (ToolRejectedException) error;
                assertThat(ex.next()).isEqualTo(ModelHint.NEXT_EVIDENCE_PATH.text());
                assertThat(ex.getIndexArgs()[0]).isEqualTo(ModelHint.ARG_OFFSET_OUT_OF_RANGE.text());
            });
    }

    @Test
    void limitClampedToMaxRows() {
        properties.getReact().setEvidenceReadMaxRows(2);
        stub("e1", numbers(5));

        JsonNode page = tools.evidenceRead("e1", null, 0, 50, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(2);
        assertThat(page.get(EvidenceView.NEXT).asInt()).isEqualTo(2);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isTrue();
    }

    @Test
    void pageOverTokenShrinksFromTail() {
        properties.getReact().setObservationMaxTokens(1);
        stub("e1", numbers(3));

        JsonNode page = tools.evidenceRead("e1", null, 0, 20, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(1);
        assertThat(page.get(EvidenceView.OFFSET).asInt()).isZero();
        assertThat(page.get(EvidenceView.NEXT).asInt()).isEqualTo(1);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isTrue();
        verify(ctx).recap(ModelHint.EVIDENCE_READ_MARK.text(
            "evidenceId", "e1",
            "path", ModelHint.EVIDENCE_READ_WHOLE.text(),
            "offset", "0",
            "end", "1"));
    }

    /** 一页放不下时先截短长文本，条数不减；短字段原样，原报文不变。 */
    @Test
    void pageOverTokenClipsLongTextFirst() {
        String body = "正".repeat(3000);
        ArrayNode rows = JsonNodeFactory.instance.arrayNode();
        for (int i = 0; i < 5; i++) {
            rows.addObject().put("id", i).put("title", "示例" + i).put("content", body);
        }
        stub("e1", rows);

        JsonNode page = tools.evidenceRead("e1", null, 0, 20, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(5);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isFalse();
        JsonNode first = page.get(EvidenceView.ITEMS).get(0);
        assertThat(first.get("title").asString()).isEqualTo("示例0");
        assertThat(first.get("content").asString()).isEqualTo(ModelHint.TEXT_CLIPPED.text(
            "text", "正".repeat(properties.getReact().getEvidenceReadTextMaxChars()),
            "length", "3000"));
        assertThat(rows.get(0).get("content").asString()).isEqualTo(body);
    }

    /** 放得下的页不截短。 */
    @Test
    void pageWithinTokenKeepsText() {
        String body = "正".repeat(200);
        ArrayNode rows = JsonNodeFactory.instance.arrayNode();
        rows.addObject().put("content", body);
        rows.addObject().put("content", body);
        stub("e1", rows);

        JsonNode page = tools.evidenceRead("e1", null, 0, 20, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).get(1).get("content").asString()).isEqualTo(body);
    }

    @Test
    void singleItemOverTokenBecomesEvidenceView() {
        properties.getReact().setObservationMaxTokens(1);
        stub("e1", numbers(1));

        JsonNode page = tools.evidenceRead("e1", null, 0, 1, toolContext);
        JsonNode item = page.get(EvidenceView.ITEMS).get(0);

        assertThat(item.get(EvidenceView.PARTIAL).asBoolean()).isTrue();
        assertThat(item.get(EvidenceView.EVIDENCE_ID).asString()).isEqualTo("e1");
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isFalse();
        assertThat(page.get(EvidenceView.NEXT).isNull()).isTrue();
    }

    @Test
    void unreachableRejected() {
        when(scope.evidence()).thenReturn(List.of());
        when(stateFacade.evidenceOf(turn, "n0")).thenReturn(List.of());

        assertThatThrownBy(() -> tools.evidenceRead("e-other", null, null, null, toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .satisfies(error -> {
                ToolRejectedException ex = (ToolRejectedException) error;
                assertThat(ex.next()).isEqualTo(ModelHint.NEXT_EVIDENCE_ID.text());
                assertThat(ex.getIndexArgs()[0]).isEqualTo(ModelHint.ARG_EVIDENCE_ID_UNREACHABLE.text());
            });
        verify(stateFacade, never()).payload(any(), any(), any());
    }

    @Test
    void blankEvidenceIdRejected() {
        assertThatThrownBy(() -> tools.evidenceRead(" ", null, null, null, toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .satisfies(error -> {
                ToolRejectedException ex = (ToolRejectedException) error;
                assertThat(ex.next()).isEqualTo(ModelHint.NEXT_EVIDENCE_ID.text());
                assertThat(ex.getIndexArgs()[0]).isEqualTo(ModelHint.ARG_EVIDENCE_ID_BLANK.text());
            });
    }

    @Test
    void missingPathRejected() {
        stub("e1", json("{\"a\":1}"));

        assertThatThrownBy(() -> tools.evidenceRead("e1", "missing", null, null, toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .satisfies(error -> {
                ToolRejectedException ex = (ToolRejectedException) error;
                assertThat(ex.next()).isEqualTo(ModelHint.NEXT_EVIDENCE_PATH.text());
                assertThat(ex.getIndexArgs()[0]).isEqualTo(ModelHint.ARG_PATH_MISSING.text());
            });
    }

    /**
     * 把本节点证据和报文挂上。
     *
     * @param evidenceId 证据 id
     * @param payload    报文
     */
    private void stub(String evidenceId, JsonNode payload) {
        when(scope.evidence()).thenReturn(List.of(head(evidenceId)));
        when(stateFacade.payload(turn, "t1", evidenceId)).thenReturn(payload);
    }

    /**
     * @param text JSON 文本
     * @return 节点
     */
    private static JsonNode json(String text) {
        return JsonCodecFactory.instance().str2node(text);
    }

    /**
     * 0 到 n-1 的数字数组。
     *
     * @param size 条数
     * @return 数组
     */
    private static ArrayNode numbers(int size) {
        ArrayNode array = JsonNodeFactory.instance.arrayNode();
        for (int i = 0, n = size; i < n; i++) {
            array.add(i);
        }
        return array;
    }

    /**
     * @param evidenceId 证据 id
     * @return 本节点成功证据
     */
    private static EvidenceHead head(String evidenceId) {
        return new EvidenceHead(evidenceId, "tool", SideEffect.NONE, EvidenceStatus.SUCCESS, null, null, null,
            FailureKind.NONE, null, null, null, null, null, List.of(), null, 1, "trace", null);
    }
}
