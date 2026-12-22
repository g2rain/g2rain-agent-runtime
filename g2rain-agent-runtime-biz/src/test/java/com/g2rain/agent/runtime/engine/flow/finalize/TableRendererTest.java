package com.g2rain.agent.runtime.engine.flow.finalize;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link TableRenderer} 从完整证据渲染表格附件。
 *
 * @author alpha
 * @since 2026/12/8
 */
class TableRendererTest {

    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /** 数组按行、对象算一行，嵌套值写成紧凑 JSON，只取指定的列并按其顺序和标题显示。 */
    @Test
    void arrayObjectNestedAndChosenColumns() {
        JsonNode list = JSON.str2node("""
            {"data":{"list":[{"b":1,"a":{"x":2}},{"a":3,"c":"z"}]}}
            """);
        JsonNode one = JSON.str2node("{\"item\":{\"id\":9,\"name\":\"n\"}}");
        List<Attachment> attached = attach(List.of(
            done("n1", 0, List.of(new TableRef("e-list", "data.list", "列表", columns("c", "a", "b")))),
            done("n2", 0, List.of(new TableRef("e-one", "item", "单条", List.of(new TableRef.Column("name", "名称")))))
        ), MapPayload.of("e-list", list, "e-one", one), 1000, 500000);

        assertThat(attached).hasSize(2);
        JsonNode rows = JSON.str2node(attached.getFirst().content());
        assertThat(rows.get("columns").toString()).isEqualTo("[\"c\",\"a\",\"b\"]");
        assertThat(rows.get("total").asInt()).isEqualTo(2);
        assertThat(rows.get("rows").get(0).get(1).asString()).isEqualTo("{\"x\":2}");
        assertThat(attached.getFirst().type()).isEqualTo(AttachmentType.TABLE);
        assertThat(attached.getFirst().title()).isEqualTo("列表");

        JsonNode objectRow = JSON.str2node(attached.get(1).content());
        assertThat(objectRow.get("total").asInt()).isEqualTo(1);
        assertThat(objectRow.get("columns").toString()).isEqualTo("[\"名称\"]");
        assertThat(objectRow.get("rows")).hasSize(1);
    }

    /** 超过行数上限：只保留前若干行，total 仍是真实行数。 */
    @Test
    void rowCap_keepsTotal() {
        JsonNode payload = JSON.str2node("{\"rows\":[{\"id\":1},{\"id\":2},{\"id\":3}]}");
        List<Attachment> attached = attach(List.of(done("n1", 0, List.of(new TableRef("e1", "rows", "三行", columns("id"))))),
            MapPayload.of("e1", payload), 2, 500000);

        JsonNode body = JSON.str2node(attached.getFirst().content());
        assertThat(body.get("total").asInt()).isEqualTo(3);
        assertThat(body.get("rows")).hasSize(2);
    }

    /** 超过字符上限：从末尾减行，total 不变。 */
    @Test
    void charCap_dropsRows() {
        String cell = "a".repeat(200);
        JsonNode payload = JSON.str2node("{\"rows\":[{\"id\":\"" + cell + "\"},{\"id\":\"" + cell + "\"},{\"id\":\"" + cell + "\"}]}");
        List<Attachment> attached = attach(List.of(done("n1", 0, List.of(new TableRef("e1", "rows", null, columns("id"))))),
            MapPayload.of("e1", payload), 1000, 400);

        JsonNode body = JSON.str2node(attached.getFirst().content());
        assertThat(body.get("total").asInt()).isEqualTo(3);
        assertThat(body.get("rows").size()).isLessThan(3);
        assertThat(attached.getFirst().content().length()).isLessThanOrEqualTo(400);
    }

    /** 千行表按字符上限留下最大前缀，0 行放不下时不挂。 */
    @Test
    void charCap_keepsLargestPrefixOfThousandRows() {
        String cell = "x".repeat(40);
        StringBuilder raw = new StringBuilder("{\"rows\":[");
        int count = 1000;
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                raw.append(',');
            }
            raw.append("{\"id\":\"").append(i).append('-').append(cell).append("\"}");
        }
        raw.append("]}");
        int maxChars = 8000;
        List<Attachment> attached = attach(List.of(done("n1", 0, List.of(new TableRef("e1", "rows", null, columns("id"))))),
            MapPayload.of("e1", JSON.str2node(raw.toString())), 1000, maxChars);

        assertThat(attached).hasSize(1);
        JsonNode body = JSON.str2node(attached.getFirst().content());
        int kept = body.get("rows").size();
        assertThat(body.get("total").asInt()).isEqualTo(count);
        assertThat(kept).isPositive().isLessThan(count);
        assertThat(attached.getFirst().content().length()).isLessThanOrEqualTo(maxChars);

        List<List<String>> prefix = new ArrayList<>();
        for (int i = 0; i < kept; i++) {
            prefix.add(List.of(i + "-" + cell));
        }
        assertThat(JSON.obj2str(new TableMaterial.Content(List.of("id"), prefix, count)).length()).isLessThanOrEqualTo(maxChars);
        prefix.add(List.of(kept + "-" + cell));
        assertThat(JSON.obj2str(new TableMaterial.Content(List.of("id"), prefix, count)).length()).isGreaterThan(maxChars);
    }

    /** 委派节点和未完成节点不渲染。 */
    @Test
    void skipsDelegatedAndUnfinished() {
        JsonNode payload = JSON.str2node("{\"rows\":[{\"id\":1}]}");
        List<Attachment> attached = attach(List.of(
            done("delegated", 1, List.of(new TableRef("e1", "rows", "委派", columns("id")))),
            running("open", List.of(new TableRef("e1", "rows", "未完成", columns("id"))))
        ), MapPayload.of("e1", payload), 1000, 500000);

        assertThat(attached).isEmpty();
    }

    /** 证据读不到：跳过并记下 table_missing。 */
    @Test
    void missingEvidence_skipsAndTraces() {
        Logger logger = (Logger) LoggerFactory.getLogger("g2rain.agent.trace");
        Level previous = logger.getLevel();
        logger.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            List<Attachment> attached = attach(List.of(done("n1", 0, List.of(new TableRef("gone", "rows", "缺", columns("id"))))),
                MapPayload.of("other", JSON.str2node("{\"rows\":[]}")), 1000, 500000);
            assertThat(attached).isEmpty();
            assertThat(appender.list.stream().map(ILoggingEvent::getFormattedMessage))
                .anyMatch(line -> line.contains("table_missing") && line.contains("nodeId=n1") && line.contains("evidenceId=gone"));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previous);
        }
    }

    private static List<TableRef.Column> columns(String... fields) {
        return Arrays.stream(fields).map(field -> new TableRef.Column(field, null)).toList();
    }

    private static TaskNode done(String nodeId, int depth, List<TableRef> tables) {
        TaskNode node = new TaskNode();
        node.setNodeId(nodeId);
        node.setStatus(NodeStatus.DONE);
        node.setDelegateDepth(depth);
        node.setResultTables(tables);
        return node;
    }

    private static TaskNode running(String nodeId, List<TableRef> tables) {
        TaskNode node = new TaskNode();
        node.setNodeId(nodeId);
        node.setStatus(NodeStatus.RUNNING);
        node.setResultTables(tables);
        return node;
    }

    private static List<Attachment> attach(List<TaskNode> nodes, MapPayload payloads, int rowMax, int maxChars) {
        RuntimeStateFacade facade = mock(RuntimeStateFacade.class);
        when(facade.payload(any(), eq("t1"), any())).thenAnswer(invocation -> {
            String evidenceId = invocation.getArgument(2);
            return payloads.get(evidenceId);
        });
        RuntimeProperties properties = new RuntimeProperties();
        properties.getAttachment().setTableRowsMax(rowMax);
        properties.getAttachment().setMaxChars(maxChars);
        properties.getAttachment().setMaxPerTurn(5);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(nodes);
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        TurnScope turn = mock(TurnScope.class);
        when(turn.graph()).thenReturn(graph);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.attachments()).thenReturn(List.of());
        List<Attachment> attached = new ArrayList<>();
        doAnswer(invocation -> {
            attached.add(invocation.getArgument(0));
            return null;
        }).when(turn).attach(any());
        new TableRenderer(facade, properties).attach(new TurnContext(new TurnRequest(), turn));
        return attached;
    }

    private record MapPayload(java.util.Map<String, JsonNode> bodies) {

        static MapPayload of(String id, JsonNode body) {
            return new MapPayload(java.util.Map.of(id, body));
        }

        static MapPayload of(String firstId, JsonNode first, String secondId, JsonNode second) {
            return new MapPayload(java.util.Map.of(firstId, first, secondId, second));
        }

        JsonNode get(String evidenceId) {
            return bodies.getOrDefault(evidenceId, NullNode.getInstance());
        }
    }
}
