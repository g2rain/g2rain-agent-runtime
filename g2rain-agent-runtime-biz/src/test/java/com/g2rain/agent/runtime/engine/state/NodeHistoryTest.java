package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.react.ChatRole;
import com.g2rain.agent.runtime.domain.react.ChatTurn;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.agent.runtime.support.tool.CapabilityToolCallback;
import com.g2rain.agent.runtime.support.tool.ExternalContent;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.NullNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * {@link NodeHistory}：重建时沿用动作上的说明；外部工具结果带外部标签。
 *
 * @author alpha
 * @since 2026/12/8
 */
class NodeHistoryTest {

    @Test
    void evidenceReadRebuildsAsMark() {
        String mark = ModelHint.EVIDENCE_READ_MARK.text(
            "evidenceId", "e9", "path", "data.list", "offset", "20", "end", "25");
        DefaultNodeScope node = nodeWith();
        node.act(NodeAction.model(1, "c1", "read", "{}", mark, true), 0);
        RuntimeProperties properties = new RuntimeProperties();

        List<ChatTurn> turns = NodeHistory.build(node, List.of(), _ -> NullNode.getInstance(),
            new TokenMeter(properties), properties.getReact(), Map.of(),
            EvidenceView.itemLimit(node.turn(), null, properties));

        String stub = turns.stream()
            .filter(turn -> turn.role() == ChatRole.TOOL)
            .map(ChatTurn::content)
            .findFirst()
            .orElseThrow();
        assertThat(stub).isEqualTo(ModelHint.EVIDENCE_READ_MARK.text(
            "evidenceId", "e9",
            "path", "data.list",
            "offset", "20",
            "end", "25"
        ));
    }

    @Test
    void externalTool_resultWrapped() {
        RuntimeProperties properties = new RuntimeProperties();
        DefaultNodeScope node = nodeWith();
        node.addEvidence(new EvidenceHead("e1", "builtin_web_fetch", SideEffect.NONE, EvidenceStatus.SUCCESS,
            true, false, null, FailureKind.NONE, null, null, null, "brief", null, List.of(), null, 1, "t", null));
        ToolCallback tool = externalTool("builtin_web_fetch");

        List<ChatTurn> turns = NodeHistory.build(node, List.of(tool),
            id -> JsonNodeFactory.instance.objectNode().put("title", "示例"),
            new TokenMeter(properties), properties.getReact(), Map.of(),
            EvidenceView.itemLimit(node.turn(), null, properties));

        String content = turns.stream()
            .filter(turn -> turn.role() == ChatRole.TOOL)
            .map(ChatTurn::content)
            .findFirst()
            .orElseThrow();
        assertThat(content).isEqualTo(ExternalContent.wrap("builtin_web_fetch", "{\"title\":\"示例\"}"));
    }

    @Test
    void normalTool_resultNotWrapped() {
        RuntimeProperties properties = new RuntimeProperties();
        DefaultNodeScope node = nodeWith();
        node.addEvidence(new EvidenceHead("e1", "lookup", SideEffect.NONE, EvidenceStatus.SUCCESS,
            true, false, null, FailureKind.NONE, null, null, null, "brief", null, List.of(), null, 1, "t", null));

        List<ChatTurn> turns = NodeHistory.build(node, List.of(),
            id -> JsonNodeFactory.instance.objectNode().put("title", "示例"),
            new TokenMeter(properties), properties.getReact(), Map.of(),
            EvidenceView.itemLimit(node.turn(), null, properties));

        String content = turns.stream()
            .filter(turn -> turn.role() == ChatRole.TOOL)
            .map(ChatTurn::content)
            .findFirst()
            .orElseThrow();
        assertThat(content).isEqualTo("{\"title\":\"示例\"}");
        assertThat(content).doesNotContain(ExternalContent.TAG);
    }

    /**
     * @return 没有证据的节点
     */
    private static DefaultNodeScope nodeWith() {
        ConversationFence fence = new ConversationFence("c1", "u1", "task-1", 0L, "trace", System.currentTimeMillis());
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("task-1");
        meta.setConversationId("c1");
        meta.setStatus(TaskStatus.RUNNING);
        turn.start(meta, new Prior(List.of(), Map.of()));
        return new DefaultNodeScope(turn, "n1", Map.of(), Map.of(), Map.of(), new ArrayList<>(),
            new ArrayList<>(), 1, 0L);
    }

    private static ToolCallback externalTool(String name) {
        Capability capability = new Capability() {
            @Override
            public CapabilitySpec spec() {
                return new CapabilitySpec(name, "外部", "desc", JsonNodeFactory.instance.objectNode(), true,
                    ToolKind.FETCH, "", "");
            }

            @Override
            public CapabilityResult call(CapabilityCall call) {
                return CapabilityResult.success("{}");
            }
        };
        CapabilityToolCallback delegate = new CapabilityToolCallback(capability, mock(EvidenceReader.class),
            mock(RuntimeStateFacade.class));
        return new BuiltinToolCallback(delegate, BuiltinToolCategory.NODE, BuiltinToolAction.READ,
            RuntimeMessage.STEP_EVIDENCE);
    }
}
