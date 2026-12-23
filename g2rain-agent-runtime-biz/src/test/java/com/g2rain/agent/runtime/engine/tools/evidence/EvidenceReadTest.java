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
import java.util.Objects;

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

        JsonNode page = tools.evidenceRead("e1", null, null, null, null, toolContext);

        assertThat(page.get(EvidenceView.PATH).asString()).isEmpty();
        assertThat(page.get(EvidenceView.VALUE)).isEqualTo(payload);
        verify(ctx).recap(ModelHint.EVIDENCE_READ_VALUE_MARK.text(
            "evidenceId", "e1",
            "path", ModelHint.EVIDENCE_READ_WHOLE.text()));
    }

    @Test
    void objectPathReturnsSubtree() {
        stub("e1", json("{\"data\":{\"id\":1}}"));

        JsonNode page = tools.evidenceRead("e1", "data", null, null, null, toolContext);

        assertThat(page.get(EvidenceView.PATH).asString()).isEqualTo("data");
        assertThat(page.get(EvidenceView.VALUE)).isEqualTo(json("{\"id\":1}"));
    }

    @Test
    void arrayFirstPage() {
        stub("e1", numbers(5));

        JsonNode page = tools.evidenceRead("e1", null, null, 2, null, toolContext);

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

        JsonNode page = tools.evidenceRead("e1", null, 4, 2, null, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(1);
        assertThat(page.get(EvidenceView.ITEMS).get(0).asInt()).isEqualTo(4);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isFalse();
        assertThat(page.get(EvidenceView.NEXT).isNull()).isTrue();
    }

    @Test
    void offsetOutOfRangeRejected() {
        stub("e1", numbers(5));

        assertThatThrownBy(() -> tools.evidenceRead("e1", null, 6, 2, null, toolContext))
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

        JsonNode page = tools.evidenceRead("e1", null, 0, 50, null, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(2);
        assertThat(page.get(EvidenceView.NEXT).asInt()).isEqualTo(2);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isTrue();
    }

    @Test
    void pageOverTokenShrinksFromTail() {
        properties.getCapacity().setContextWindowTokens(1);
        stub("e1", numbers(3));

        JsonNode page = tools.evidenceRead("e1", null, 0, 20, null, toolContext);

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

    /** 一页放不下时从尾部减条，留下的条目正文不截短。 */
    @Test
    void pageOverTokenShrinksItemsKeepsText() {
        properties.getCapacity().setContextWindowTokens(4000);
        String body = "正".repeat(200);
        ArrayNode rows = JsonNodeFactory.instance.arrayNode();
        for (int i = 0; i < 8; i++) {
            rows.addObject().put("id", i).put("title", "示例" + i).put("content", body);
        }
        stub("e1", rows);

        JsonNode page = tools.evidenceRead("e1", null, 0, 20, null, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).size()).isLessThan(8);
        assertThat(page.get(EvidenceView.ITEMS).size()).isGreaterThanOrEqualTo(1);
        for (JsonNode item : page.get(EvidenceView.ITEMS)) {
            assertThat(item.has(EvidenceView.PARTIAL)).isFalse();
            assertThat(item.get("content").asString()).isEqualTo(body);
        }
        assertThat(page.get(EvidenceView.ITEMS).get(0).get("title").asString()).isEqualTo("示例0");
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

        JsonNode page = tools.evidenceRead("e1", null, 0, 20, null, toolContext);

        assertThat(page.get(EvidenceView.ITEMS).get(1).get("content").asString()).isEqualTo(body);
    }

    @Test
    void singleItemOverTokenBecomesEvidenceView() {
        properties.getCapacity().setContextWindowTokens(1);
        stub("e1", numbers(1));

        JsonNode page = tools.evidenceRead("e1", null, 0, 1, null, toolContext);
        JsonNode item = page.get(EvidenceView.ITEMS).get(0);

        assertThat(item.get(EvidenceView.PARTIAL).asBoolean()).isTrue();
        assertThat(item.get(EvidenceView.EVIDENCE_ID).asString()).isEqualTo("e1");
        assertThat(item.get(EvidenceView.PATH).asString()).isEqualTo("[0]");
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isFalse();
        assertThat(page.get(EvidenceView.NEXT).isNull()).isTrue();
    }

    @Test
    void unreachableRejected() {
        when(scope.evidence()).thenReturn(List.of());
        when(stateFacade.evidenceOf(turn, "n0")).thenReturn(List.of());

        assertThatThrownBy(() -> tools.evidenceRead("e-other", null, null, null, null, toolContext))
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
        assertThatThrownBy(() -> tools.evidenceRead(" ", null, null, null, null, toolContext))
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

        assertThatThrownBy(() -> tools.evidenceRead("e1", "missing", null, null, null, toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .satisfies(error -> {
                ToolRejectedException ex = (ToolRejectedException) error;
                assertThat(ex.next()).isEqualTo(ModelHint.NEXT_EVIDENCE_PATH.text());
                assertThat(ex.getIndexArgs()[0]).isEqualTo(ModelHint.ARG_PATH_MISSING.text());
            });
    }

    /** 长文本按 next 分段读完，拼回去等于原文。 */
    @Test
    void longTextSegmentsByNext() {
        properties.getCapacity().setContextWindowTokens(1);
        String original = "正文".repeat(80);
        stub("e1", JsonNodeFactory.instance.stringNode(original));

        StringBuilder joined = new StringBuilder();
        Integer offset = 0;
        while (Objects.nonNull(offset)) {
            JsonNode page = tools.evidenceRead("e1", null, offset, null, null, toolContext);
            joined.append(page.get(EvidenceView.VALUE).asString());
            offset = page.get(EvidenceView.NEXT).isNull() ? null : page.get(EvidenceView.NEXT).asInt();
        }

        assertThat(joined.toString()).isEqualTo(original);
    }

    /** 分段边界不拆开 UTF-16 代理对。 */
    @Test
    void segmentDoesNotSplitSurrogatePair() {
        properties.getCapacity().setContextWindowTokens(1);
        String original = "a😀b😀c";
        stub("e1", JsonNodeFactory.instance.stringNode(original));

        JsonNode first = tools.evidenceRead("e1", null, 0, 2, null, toolContext);
        String piece = first.get(EvidenceView.VALUE).asString();
        assertThat(unpairedSurrogate(piece)).isFalse();
        int next = first.get(EvidenceView.NEXT).isNull() ? piece.length() : first.get(EvidenceView.NEXT).asInt();
        assertThat(original.substring(first.get(EvidenceView.OFFSET).asInt(), next)).isEqualTo(piece);
    }

    /** 对象里的长文本字段可按 path 分段读完。 */
    @Test
    void objectTextFieldReadableInSegments() {
        properties.getCapacity().setContextWindowTokens(1);
        String body = "字段".repeat(60);
        stub("e1", json("{\"note\":\"" + body + "\"}"));

        StringBuilder joined = new StringBuilder();
        Integer offset = 0;
        while (Objects.nonNull(offset)) {
            JsonNode page = tools.evidenceRead("e1", "note", offset, null, null, toolContext);
            joined.append(page.get(EvidenceView.VALUE).asString());
            offset = page.get(EvidenceView.NEXT).isNull() ? null : page.get(EvidenceView.NEXT).asInt();
        }

        assertThat(joined.toString()).isEqualTo(body);
    }

    /** 单条数组元素超限时返回引用，可按引用 path 继续读。 */
    @Test
    void singleArrayItemOverLimitReturnsReference() {
        properties.getCapacity().setContextWindowTokens(1);
        String body = "条目".repeat(80);
        ArrayNode rows = JsonNodeFactory.instance.arrayNode();
        rows.addObject().put("content", body);
        stub("e1", rows);

        JsonNode page = tools.evidenceRead("e1", null, 0, 1, null, toolContext);
        JsonNode item = page.get(EvidenceView.ITEMS).get(0);
        assertThat(item.get(EvidenceView.PARTIAL).asBoolean()).isTrue();
        String itemPath = item.get(EvidenceView.PATH).asString();
        assertThat(itemPath).isEqualTo("[0]");

        properties.getCapacity().setContextWindowTokens(128000);
        JsonNode again = tools.evidenceRead("e1", itemPath, null, null, null, toolContext);
        assertThat(again.get(EvidenceView.VALUE).get("content").asString()).isEqualTo(body);
    }

    /** 关键词多次命中给出完整路径和字符下标，可据此回读原文。 */
    @Test
    void keywordHitsReturnPathAndOffset() {
        stub("e1", json("{\"title\":\"Hello World\",\"body\":\"say hello again\"}"));

        JsonNode page = tools.evidenceRead("e1", null, null, null, "hello", toolContext);

        assertThat(page.get(EvidenceView.TOTAL).asInt()).isEqualTo(2);
        JsonNode first = page.get(EvidenceView.ITEMS).get(0);
        JsonNode second = page.get(EvidenceView.ITEMS).get(1);
        assertThat(first.get(EvidenceView.PATH).asString()).isEqualTo("title");
        assertThat(first.get(EvidenceView.OFFSET).asInt()).isZero();
        assertThat(second.get(EvidenceView.PATH).asString()).isEqualTo("body");
        assertThat(second.get(EvidenceView.OFFSET).asInt()).isEqualTo(4);

        JsonNode title = tools.evidenceRead("e1", first.get(EvidenceView.PATH).asString(),
            first.get(EvidenceView.OFFSET).asInt(), 5, null, toolContext);
        assertThat(title.get(EvidenceView.VALUE).asString()).isEqualToIgnoringCase("Hello");
        verify(ctx).recap(ModelHint.EVIDENCE_SEARCH_MARK.text(
            "evidenceId", "e1",
            "path", ModelHint.EVIDENCE_READ_WHOLE.text(),
            "keyword", "hello",
            "total", "2"));
    }

    /** 关键词没有命中时返回空页，total 为 0。 */
    @Test
    void keywordNoHitReturnsEmptyPage() {
        stub("e1", json("{\"title\":\"示例\"}"));

        JsonNode page = tools.evidenceRead("e1", null, null, null, "没有", toolContext);

        assertThat(page.get(EvidenceView.TOTAL).asInt()).isZero();
        assertThat(page.get(EvidenceView.ITEMS).size()).isZero();
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isFalse();
    }

    /** 50 万字符长文本：窗口 128000 时单次读取在 5 秒内返回，不超过上限，且还有后续。 */
    @Test
    void longTextSegmentFitsUnderCapQuickly() {
        properties.getCapacity().setContextWindowTokens(128000);
        String original = "a".repeat(500_000);
        stub("e1", JsonNodeFactory.instance.stringNode(original));
        int cap = EvidenceView.itemLimit(turn, null, properties);
        TokenMeter meter = new TokenMeter(properties);

        long began = System.nanoTime();
        JsonNode page = tools.evidenceRead("e1", null, 0, null, null, toolContext);
        long elapsedMs = (System.nanoTime() - began) / 1_000_000L;

        assertThat(elapsedMs).isLessThan(5000L);
        assertThat(meter.count(page)).isLessThanOrEqualTo(cap);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isTrue();
        assertThat(page.get(EvidenceView.NEXT).asInt()).isGreaterThan(0);
        assertThat(page.get(EvidenceView.NEXT).asInt()).isLessThan(original.length());
    }

    /** 文本分段 limit 为 0 时按 1 个字符处理，next 大于起点。 */
    @Test
    void textSegmentLimitZeroReturnsOneChar() {
        stub("e1", JsonNodeFactory.instance.stringNode("abcdef"));

        JsonNode page = tools.evidenceRead("e1", null, 0, 0, null, toolContext);

        assertThat(page.get(EvidenceView.VALUE).asString()).hasSize(1);
        assertThat(page.get(EvidenceView.OFFSET).asInt()).isZero();
        assertThat(page.get(EvidenceView.NEXT).asInt()).isGreaterThan(0);
    }

    /** 关键词前有 İ 时，返回的 offset 与原文位置一致（不因 toLowerCase 变长而错位）。 */
    @Test
    void keywordOffsetMatchesOriginalWhenIWithDotBeforeHit() {
        String body = "İhello";
        stub("e1", JsonNodeFactory.instance.stringNode(body));

        JsonNode page = tools.evidenceRead("e1", null, null, null, "hello", toolContext);

        int at = page.get(EvidenceView.ITEMS).get(0).get(EvidenceView.OFFSET).asInt();
        assertThat(at).isEqualTo(body.indexOf("hello"));
        assertThat(body.substring(at, at + 5)).isEqualTo("hello");
    }

    /** 命中数超过一页时 total 为全部命中，items 只有本页条数。 */
    @Test
    void keywordHitsPageReportsTotalBeyondItems() {
        String body = "xhit ".repeat(30);
        stub("e1", JsonNodeFactory.instance.stringNode(body));

        JsonNode page = tools.evidenceRead("e1", null, 0, 3, "hit", toolContext);

        assertThat(page.get(EvidenceView.TOTAL).asInt()).isEqualTo(30);
        assertThat(page.get(EvidenceView.ITEMS).size()).isEqualTo(3);
        assertThat(page.get(EvidenceView.MORE).asBoolean()).isTrue();
        assertThat(page.get(EvidenceView.NEXT).asInt()).isEqualTo(3);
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

    /**
     * 文本里是否有拆开的代理对。
     *
     * @param text 文本
     * @return 存在未配对的高位或低位代理
     */
    private static boolean unpairedSurrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    return true;
                }
                i++;
            } else if (Character.isLowSurrogate(ch)) {
                return true;
            }
        }
        return false;
    }
}
