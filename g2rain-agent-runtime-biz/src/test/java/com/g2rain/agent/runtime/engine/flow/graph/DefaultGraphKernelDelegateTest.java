package com.g2rain.agent.runtime.engine.flow.graph;

import com.g2rain.agent.runtime.domain.graph.EdgeType;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.GraphStep;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskEdge;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultGraphKernel} 委派链损坏用例 N12。
 *
 * @author alpha
 * @since 2026/11/22
 */
class DefaultGraphKernelDelegateTest {

    /** N12：损坏父节点产出 MarkNode(FAILED)，内核本身不改节点。 */
    @Test
    void n12_kernel_marksBrokenDelegateParent() {
        TaskNode parent = new TaskNode();
        parent.setNodeId("parent");
        parent.setStatus(NodeStatus.WAITING_DELEGATE);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(parent));
        graph.setEdges(List.of(new TaskEdge("missing", "parent", EdgeType.DELEGATE)));

        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(graph);
        when(turn.checkpoint()).thenReturn(Optional.empty());

        GraphFrame frame = new GraphFrame(turn, List.of(), null, null, null, null, null, null);
        frame.markWakeDone();
        GraphKernel.Decision decision = new DefaultGraphKernel().next(frame);

        assertThat(decision.step()).isInstanceOf(GraphStep.ResolveIdle.class);
        assertThat(decision.effects()).containsExactly(new GraphEffect.MarkNode(
            "parent", NodeStatus.FAILED, RuntimeErrorCode.DELEGATE_BROKEN.code(),
            RuntimeMessage.NODE_DELEGATE_BROKEN.text()));
        assertThat(parent.getStatus()).isEqualTo(NodeStatus.WAITING_DELEGATE);
    }
}
