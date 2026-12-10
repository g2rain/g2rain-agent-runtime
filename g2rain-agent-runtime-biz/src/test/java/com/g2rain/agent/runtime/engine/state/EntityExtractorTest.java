package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.ShareScope;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.EntitySeed;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spec.EntitySpec;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.support.PlatformCatalog;
import com.g2rain.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link EntityExtractor} 主要分支：共享校验、产出捕获、persist 并入。
 *
 * @author alpha
 * @since 2026/12/10
 */
class EntityExtractorTest {

    private PlatformCatalog platformCatalog;

    private RuntimeProperties properties;

    private EntityExtractor extractor;

    @BeforeEach
    void setUp() {
        platformCatalog = mock(PlatformCatalog.class);
        when(platformCatalog.keys()).thenReturn(Set.of("userId"));
        properties = new RuntimeProperties();
        extractor = new EntityExtractor(platformCatalog, properties);
    }

    @Test
    void requireShareable_nullContract_noop() {
        extractor.requireShareable(null);
    }

    @Test
    void requireShareable_platformKey_rejects() {
        OutputSpec spec = new OutputSpec();
        spec.setShare(ShareScope.TASK);
        SkillContract contract = new SkillContract();
        contract.setOutputs(Map.of("userId", spec));

        assertThatThrownBy(() -> extractor.requireShareable(contract))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.PLATFORM_FIELD_FORBIDDEN.code());
    }

    @Test
    void captureOutputs_sharesAndNotesEntity() {
        EntitySpec entity = new EntitySpec();
        entity.setType("article");
        entity.setId("id");
        entity.setName("name");
        OutputSpec spec = new OutputSpec();
        spec.setShare(ShareScope.TASK);
        spec.setEntity(entity);
        SkillContract contract = new SkillContract();
        contract.setOutputs(Map.of("article", spec));

        ObjectNode value = JsonNodeFactory.instance.objectNode();
        value.put("id", "a1");
        value.put("name", "标题");
        Fixture fixture = fixture(Map.of("article", sourced(value)));

        extractor.captureOutputs(fixture.node(), contract);

        assertThat(fixture.turn().shared()).containsKey("article");
        List<EntitySeed> seeds = fixture.node().note(NodeNote.ENTITY_OUTPUTS);
        assertThat(seeds).hasSize(1);
        assertThat(seeds.getFirst().type()).isEqualTo("article");
        assertThat(seeds.getFirst().id()).isEqualTo("a1");
    }

    @Test
    void captureOutputs_sessionShare_writesSessionShared() {
        OutputSpec spec = new OutputSpec();
        spec.setShare(ShareScope.SESSION);
        SkillContract contract = new SkillContract();
        contract.setOutputs(Map.of("token", spec));
        Fixture fixture = fixture(Map.of("token", sourced("t")));

        extractor.captureOutputs(fixture.node(), contract);

        assertThat(fixture.turn().sessionShared()).containsKey("token");
        assertThat(fixture.turn().shared()).isEmpty();
    }

    @Test
    void collect_mergesEvidenceAndDoneOutputs() {
        Fixture fixture = fixture(Map.of());
        ObjectNode attrs = JsonNodeFactory.instance.objectNode().put("title", "t");
        EntitySeed evidenceSeed = new EntitySeed("article", "e1", "证", attrs);
        fixture.node().addEvidence(successHead("ev-1", List.of(evidenceSeed)));

        EntitySeed outputSeed = new EntitySeed("article", "o1", "产",
            JsonNodeFactory.instance.objectNode().put("k", "v"));
        fixture.node().note(NodeNote.ENTITY_OUTPUTS, List.of(outputSeed));
        fixture.graphNode().setStatus(NodeStatus.DONE);

        extractor.collect(fixture.turn());

        assertThat(fixture.turn().entityIndex()).containsKeys("article:e1", "article:o1");
        assertThat(fixture.node().note(NodeNote.ENTITY_OUTPUTS)).isNull();
        assertThat(fixture.turn().entityIndex().get("article:o1").attrs().isEmpty()).isTrue();
    }

    @Test
    void collect_skipsOtherTraceAndFillsOrphanTaskId() {
        Fixture fixture = fixture(Map.of());
        EntitySeed seed = new EntitySeed("article", "x1", "旧", JsonNodeFactory.instance.objectNode());
        EvidenceHead otherTrace = new EvidenceHead("ev-x", "tool", SideEffect.NONE, EvidenceStatus.SUCCESS,
            true, false, null, FailureKind.NONE, null, null, null, null, null, List.of(seed), null, 1,
            "other-trace", null);
        fixture.node().addEvidence(otherTrace);
        fixture.turn().entityIndex().put("article:orphan",
            new EntityEntry("article", "orphan", "孤", JsonNodeFactory.instance.objectNode(), null, null, 1L, 1));

        extractor.collect(fixture.turn());

        assertThat(fixture.turn().entityIndex()).doesNotContainKey("article:x1");
        assertThat(fixture.turn().entityIndex().get("article:orphan").taskId()).isEqualTo("t1");
    }

    @Test
    void collect_evictsLeastRecentWhenOverLimit() {
        properties.getState().setEntitiesMax(1);
        Fixture fixture = fixture(Map.of());
        fixture.turn().entityIndex().put("article:old",
            new EntityEntry("article", "old", "旧", JsonNodeFactory.instance.objectNode(), "t1", null, 1L, 1));
        fixture.turn().entityIndex().put("article:new",
            new EntityEntry("article", "new", "新", JsonNodeFactory.instance.objectNode(), "t1", null, 9L, 1));

        extractor.collect(fixture.turn());

        assertThat(fixture.turn().entityIndex()).containsOnlyKeys("article:new");
    }

    @Test
    void collect_withoutTask_noop() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 0L, "trace", System.currentTimeMillis());
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
        turn.entityIndex().put("article:a",
            new EntityEntry("article", "a", "a", JsonNodeFactory.instance.objectNode(), null, null, 1L, 1));

        extractor.collect(turn);

        assertThat(turn.entityIndex().get("article:a").taskId()).isNull();
    }

    private Fixture fixture(Map<String, Sourced<?>> outputs) {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setConversationId("c1");
        TaskNode graphNode = new TaskNode();
        graphNode.setNodeId("n1");
        graphNode.setStatus(NodeStatus.RUNNING);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(graphNode));
        ConversationFence fence = new ConversationFence("c1", "u1", "t1", 1L, "trace", System.currentTimeMillis());
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            meta, graph, null, new HashMap<>(), null, new HashMap<>(), 60);
        DefaultNodeScope node = new DefaultNodeScope(turn, "n1", Map.of(), new HashMap<>(outputs), Map.of(),
            new ArrayList<>(), new ArrayList<>(), 0, 0L);
        turn.attach(node);
        return new Fixture(turn, node, graphNode);
    }

    private static Sourced<?> sourced(Object value) {
        return new Sourced<>(value, new Source(SourceType.EVIDENCE, "e1", "id"), false);
    }

    private static EvidenceHead successHead(String id, List<EntitySeed> entities) {
        return new EvidenceHead(id, "tool", SideEffect.NONE, EvidenceStatus.SUCCESS, true, false, null,
            FailureKind.NONE, null, null, null, null, null, entities, null, 1, "trace", null);
    }

    private record Fixture(DefaultTurnScope turn, DefaultNodeScope node, TaskNode graphNode) {
    }
}
