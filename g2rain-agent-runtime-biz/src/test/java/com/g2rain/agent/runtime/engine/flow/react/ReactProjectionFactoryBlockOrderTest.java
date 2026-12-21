package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.InputSpec;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.DelegateResult;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link ReactProjectionFactory#blocks} 按「数据在前、说明在后」排列。
 *
 * @author alpha
 * @since 2026/12/14
 */
class ReactProjectionFactoryBlockOrderTest {

    @Test
    void blocks_followDataThenGuideOrder() {
        TaskNode current = new TaskNode();
        current.setNodeId("n1");
        current.setTitle("当前");
        current.setStatus(NodeStatus.RUNNING);
        TaskNode other = new TaskNode();
        other.setNodeId("n2");
        other.setTitle("下一步");
        other.setStatus(NodeStatus.READY);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(current, other));

        TurnScope turn = mock(TurnScope.class);
        when(turn.graph()).thenReturn(graph);
        when(turn.shared()).thenReturn(Map.of(
            "sharedKey", new Sourced<>("sv", new Source(SourceType.USER, "m1", ""), false)));
        when(turn.sessionShared()).thenReturn(Map.of());
        when(turn.prior()).thenReturn(Optional.of(new Prior(
            List.of(new TaskRecord("t0", 1L, "旧目标", TaskStatus.SUCCEEDED, "摘要", "原话", null, null, List.of(),
                List.of(), 1L)),
            Map.of("article:1", new EntityEntry("article", "1", "标题", JsonNodeFactory.instance.objectNode(),
                "t0", null, 1L, 1)))));

        NodeScope node = mock(NodeScope.class);
        when(node.turn()).thenReturn(turn);
        when(node.nodeId()).thenReturn("n1");
        when(node.inputs()).thenReturn(Map.of(
            "title", new Sourced<>("t", new Source(SourceType.USER, "m1", ""), false)));
        when(node.outputs()).thenReturn(Map.of(
            "id", new Sourced<>("1", new Source(SourceType.EVIDENCE, "e1", "data.id"), false)));
        when(node.state()).thenReturn(Map.of());
        when(node.evidence()).thenReturn(List.of(
            EvidenceHead.started("e1", "lookup", SideEffect.NONE, null, null, null, 1, "trace")));
        when(node.note(any())).thenReturn(null);
        when(node.note(eq(NodeNote.DELEGATE_RESULT)))
            .thenReturn(new DelegateResult("other.skill", NodeStatus.FAILED, "E1", "失败"));

        SkillContract contract = new SkillContract();
        contract.getInputs().put("title", new InputSpec());
        contract.getOutputs().put("id", new OutputSpec());

        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn("builtin_web_fetch");
        when(definition.inputSchema()).thenReturn("{}");
        ToolCallback raw = mock(ToolCallback.class);
        when(raw.getToolDefinition()).thenReturn(definition);
        BuiltinToolCallback capabilityTool = new BuiltinToolCallback(raw, BuiltinToolCategory.NODE,
            BuiltinToolAction.READ, RuntimeMessage.STEP_EVIDENCE);

        Capability capability = new Capability() {
            @Override
            public CapabilitySpec spec() {
                return new CapabilitySpec("builtin_web_fetch", "读取网页", "desc",
                    JsonNodeFactory.instance.objectNode(), true, ToolKind.FETCH, "摘要", "先查再读");
            }

            @Override
            public CapabilityResult call(CapabilityCall call) {
                return CapabilityResult.success("{}");
            }
        };

        RuntimeStateFacade stateFacade = mock(RuntimeStateFacade.class);
        when(stateFacade.outputsOf(any(), any())).thenReturn(Map.of(
            "dep", new Sourced<>("d", new Source(SourceType.NODE_OUTPUT, "n0", "id"), false)));

        PhaseHint phaseHint = mock(PhaseHint.class);
        when(phaseHint.hint(any(), any(), any(), anyBoolean())).thenReturn(null);
        RuntimeProperties properties = new RuntimeProperties();
        ReactProjectionFactory factory = new ReactProjectionFactory(phaseHint, properties, stateFacade,
            new CapabilityCatalog(List.of(capability)),
            new com.g2rain.agent.runtime.support.token.TokenMeter(properties));

        PromptAssembleRequest request = new PromptAssembleRequest(
            List.of(), List.of(capabilityTool), node, "n1", List.of("n0"),
            "手册", "完成本步", "用户诉求", "委派目录", "人设", null, contract, null, false,
            List.of(new EvidenceReader.EvidenceExtract("n0", "e0", "lookup", "id", "data.id",
                JsonNodeFactory.instance.objectNode())), null, null);

        assertThat(factory.blocks(request).stream().map(ReactProjection.TaggedBlock::tag))
            .containsExactly(
                ReactProjection.BlockTag.EVIDENCE_DIGEST,
                ReactProjection.BlockTag.UPSTREAM_EVIDENCE,
                ReactProjection.BlockTag.DEPENDENCY_OUTPUTS,
                ReactProjection.BlockTag.SHARED,
                ReactProjection.BlockTag.PRIOR,
                ReactProjection.BlockTag.DELEGATE_RESULT,
                ReactProjection.BlockTag.INPUT_SCHEMA,
                ReactProjection.BlockTag.OUTPUT_SCHEMA,
                ReactProjection.BlockTag.TOOL_CATALOG,
                ReactProjection.BlockTag.CAPABILITY_GUIDE,
                ReactProjection.BlockTag.TASK_PLAN,
                ReactProjection.BlockTag.NODE_GOAL);
    }
}
