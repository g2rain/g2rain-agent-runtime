package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.state.task.NodeSpace;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.SourceType;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link StateCodec} 往返用例。
 *
 * @author alpha
 * @since 2026/11/22
 */
class StateCodecRoundTripTest {

    /** C1：栅栏往返（含 null 字段）；编码不含 version 与 null 字段。 */
    @Test
    void c1_fence_roundTrip_skipsVersionAndNulls() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 7L, null, 1_700_000_000_000L);

        Map<String, String> encoded = StateCodec.fenceHash(fence);

        assertThat(encoded).doesNotContainKey("version");
        assertThat(encoded).doesNotContainKeys("activeTaskId", "lastTraceId");
        assertThat(encoded).containsKey("userId");

        Map<String, String> withVersion = new HashMap<>(encoded);
        withVersion.put("version", "7");
        assertThat(StateCodec.fence("c1", withVersion)).isEqualTo(fence);
    }

    /** C2：共享值往返；空共享不写任务 Hash 字段。 */
    @Test
    void c2_shared_roundTrip_emptyOmitsField() {
        Map<String, Sourced<?>> shared = Map.of(
            "k", new Sourced<>("v", new Source(SourceType.USER, "m1", ""), false));

        Map<String, String> encoded = StateCodec.sharedHash(shared);
        assertThat(StateCodec.shared(encoded)).isEqualTo(shared);

        Map<String, String> hash = StateCodec.taskHash(metadata(), graph("n1"), null, Map.of(), null,
            Map.of(), Map.of());
        assertThat(hash).doesNotContainKey(StateCodec.FIELD_SHARED);
        assertThat(StateCodec.taskShared(null)).isEmpty();
    }

    /** C3：断点、前情空则不写字段；空白解码为 null。 */
    @Test
    void c3_checkpointAndPrior_nullOmitsField() {
        assertThat(StateCodec.checkpoint("")).isNull();
        assertThat(StateCodec.prior("")).isNull();
        assertThat(StateCodec.checkpoint(null)).isNull();
        assertThat(StateCodec.prior(null)).isNull();

        TaskCheckpoint checkpoint = new TaskCheckpoint();
        checkpoint.setCheckpointId("cp-1");
        Prior prior = new Prior(List.of(), Map.of());
        Map<String, String> hash = StateCodec.taskHash(metadata(), graph("n1"), checkpoint, Map.of(), prior,
            Map.of(), Map.of());
        assertThat(StateCodec.checkpoint(hash.get(StateCodec.FIELD_CHECKPOINT)).getCheckpointId()).isEqualTo("cp-1");
        assertThat(StateCodec.prior(hash.get(StateCodec.FIELD_PRIOR))).isEqualTo(prior);

        Map<String, String> empty = StateCodec.taskHash(metadata(), graph("n1"), null, Map.of(), null,
            Map.of(), Map.of());
        assertThat(empty).doesNotContainKey(StateCodec.FIELD_CHECKPOINT);
        assertThat(empty).doesNotContainKey(StateCodec.FIELD_PRIOR);
    }

    /** C4：证据按发生顺序往返，不按轮次重排。 */
    @Test
    void c4_evidence_roundTrip_keepsOccurrenceOrder() {
        EvidenceHead late = head("e2", 2);
        EvidenceHead early = head("e1", 1);
        Map<String, List<EvidenceHead>> evidence = new LinkedHashMap<>();
        evidence.put("n1", List.of(late, early));
        Map<String, String> hash = StateCodec.taskHash(metadata(), graph("n1"), null, Map.of(), null,
            Map.of(), evidence);

        List<EvidenceHead> decoded = StateCodec.evidence(hash.get(StateCodec.EVIDENCE_PREFIX + "n1"));
        assertThat(decoded).extracting(EvidenceHead::evidenceId).containsExactly("e2", "e1");
        assertThat(decoded).extracting(EvidenceHead::round).containsExactly(2, 1);
    }

    /** 任务 Hash 整份往返：图节点顺序、空间与证据一致。 */
    @Test
    void taskHash_roundTrip_preservesGraphOrderSpaceAndEvidence() {
        TaskGraph graph = graph("n2", "n1");
        NodeSpace space = new NodeSpace(Map.of(), Map.of("out", sourced("v")), Map.of("memo", "x"), 1, 2L, List.of());
        Map<String, NodeSpace> spaces = Map.of("n2", space);
        Map<String, List<EvidenceHead>> evidence = Map.of("n2", List.of(head("e1", 1), head("e2", 2)));
        Map<String, Sourced<?>> shared = Map.of("k", sourced("s"));
        TaskCheckpoint checkpoint = new TaskCheckpoint();
        checkpoint.setCheckpointId("cp-1");
        Prior prior = new Prior(List.of(record()), Map.of());

        Map<String, String> hash = StateCodec.taskHash(metadata(), graph, checkpoint, shared, prior, spaces, evidence);

        assertThat(StateCodec.metadata(hash.get(StateCodec.FIELD_METADATA)).getTaskId()).isEqualTo("t1");
        assertThat(StateCodec.graph(hash.get(StateCodec.FIELD_GRAPH)).getNodes())
            .extracting(TaskNode::getNodeId)
            .containsExactly("n2", "n1");
        assertThat(StateCodec.space(hash.get(StateCodec.SPACE_PREFIX + "n2")).outputs().get("out").value())
            .isEqualTo("v");
        assertThat(StateCodec.evidence(hash.get(StateCodec.EVIDENCE_PREFIX + "n2")))
            .extracting(EvidenceHead::evidenceId)
            .containsExactly("e1", "e2");
        assertThat(hash).doesNotContainKey(StateCodec.SPACE_PREFIX + "n1");
        assertThat(hash).doesNotContainKey(StateCodec.EVIDENCE_PREFIX + "n1");
    }

    /** 节点空间 JSON 往返：输入、产出、便签、动作、轮次、token 完全一致。 */
    @Test
    void space_roundTrip_preservesInputsOutputsMemoActionsRoundsTokens() {
        NodeAction model = NodeAction.model(2, "c1", "builtin_ask", "{\"q\":\"x\"}", "asked");
        NodeAction user = NodeAction.user(3, "用户已确认");
        NodeSpace space = new NodeSpace(
            Map.of("in", sourced("input-v")),
            Map.of("out", sourced("output-v")),
            Map.of("memo", "note-1"),
            3,
            42L,
            List.of(model, user));

        Map<String, String> hash = StateCodec.taskHash(metadata(), graph("n1"), null, Map.of(), null,
            Map.of("n1", space), Map.of());
        NodeSpace decoded = StateCodec.space(hash.get(StateCodec.SPACE_PREFIX + "n1"));

        assertThat(decoded).isEqualTo(space);
        assertThat(decoded.inputs().get("in").value()).isEqualTo("input-v");
        assertThat(decoded.outputs().get("out").value()).isEqualTo("output-v");
        assertThat(decoded.state()).containsEntry("memo", "note-1");
        assertThat(decoded.actions()).containsExactly(model, user);
        assertThat(decoded.rounds()).isEqualTo(3);
        assertThat(decoded.tokens()).isEqualTo(42L);
        assertThat(decoded.actions().get(0).actor()).isEqualTo(DialogueRole.AGENT);
        assertThat(decoded.actions().get(1).actor()).isEqualTo(DialogueRole.USER);
    }

    private static TaskMetadata metadata() {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setConversationId("c1");
        meta.setStatus(TaskStatus.RUNNING);
        return meta;
    }

    private static TaskGraph graph(String... nodeIds) {
        TaskGraph graph = new TaskGraph();
        java.util.ArrayList<TaskNode> nodes = new java.util.ArrayList<>();
        for (String nodeId : nodeIds) {
            TaskNode node = new TaskNode();
            node.setNodeId(nodeId);
            node.setStatus(NodeStatus.READY);
            nodes.add(node);
        }
        graph.setNodes(nodes);
        return graph;
    }

    private static EvidenceHead head(String id, int round) {
        return new EvidenceHead(id, "tool", SideEffect.NONE, EvidenceStatus.SUCCESS, true, false, null,
            FailureKind.NONE, null, null, "{}", "ok", null, List.of(), null, round, "trace", null);
    }

    private static Sourced<?> sourced(String value) {
        return new Sourced<>(value, new Source(SourceType.USER, "m1", ""), false);
    }

    private static TaskRecord record() {
        return new TaskRecord("t0", 1L, "goal", TaskStatus.SUCCEEDED, "done", null, null, null, List.of(), List.of(),
            1L);
    }
}
