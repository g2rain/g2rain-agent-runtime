package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.react.ChatRole;
import com.g2rain.agent.runtime.domain.react.ChatTurn;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.task.EvidenceReadMark;
import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.NullNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link NodeHistory}：证据回读动作还原为读取存根。
 *
 * @author alpha
 * @since 2026/12/8
 */
class NodeHistoryTest {

    @Test
    void evidenceReadRebuildsAsMark() {
        EvidenceReadMark mark = new EvidenceReadMark("e9", "data.list", 20, 5);
        DefaultNodeScope node = nodeWith();
        node.act(NodeAction.model(1, "c1", EvidenceReadMark.TOOL, "{}", mark.json()), 0);
        RuntimeProperties properties = new RuntimeProperties();

        List<ChatTurn> turns = NodeHistory.build(node, List.of(), _ -> NullNode.getInstance(),
            new TokenMeter(properties), properties.getReact(), Map.of());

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

    /**
     * @return 没有证据的节点
     */
    private static DefaultNodeScope nodeWith() {
        ConversationFence fence = new ConversationFence("c1", "u1", "task-1", 0L, "trace", System.currentTimeMillis());
        DefaultTurnScope turn = TurnScopes.create("1", "u1", "trace", fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("task-1");
        meta.setConversationId("c1");
        meta.setStatus(TaskStatus.RUNNING);
        turn.start(meta, new Prior(List.of(), Map.of(), List.of()));
        return new DefaultNodeScope(turn, "n1", Map.of(), Map.of(), Map.of(), new ArrayList<>(),
            new ArrayList<>(), 1, 0L);
    }
}
