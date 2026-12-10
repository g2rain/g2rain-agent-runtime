package com.g2rain.agent.runtime.engine.tools.builtin;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.finish.NodeFinisher;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.ModelHint;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link ControlBuiltinTools#delegate} 拒绝原因。
 *
 * @author alpha
 * @since 2026/12/10
 */
class ControlBuiltinToolsDelegateTest {

    @Test
    void blankSkillKey_rejected() {
        ToolRejectedException ex = assertThrows(ToolRejectedException.class,
            () -> tools().delegate(" ", null, context(List.of("lookup"))));

        assertEquals(ModelHint.ARG_SKILL_KEY_BLANK.text(), ex.getIndexArgs()[0]);
    }

    @Test
    void depthExceeded_rejected() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getState().setDelegateMaxDepth(0);
        ControlBuiltinTools tools = new ControlBuiltinTools(mock(NodeFinisher.class), properties, mock(EvidenceReader.class));

        ToolRejectedException ex = assertThrows(ToolRejectedException.class,
            () -> tools.delegate("lookup", null, context(List.of("lookup"))));

        assertEquals(ModelHint.DELEGATE_DEPTH_EXCEEDED.text(), ex.getIndexArgs()[0]);
        assertEquals(ModelHint.NEXT_NO_DELEGATE.text(), ex.next());
    }

    private static ControlBuiltinTools tools() {
        return new ControlBuiltinTools(mock(NodeFinisher.class), new RuntimeProperties(), mock(EvidenceReader.class));
    }

    private static ToolContext context(List<String> catalog) {
        ToolExecutionContext ctx = mock(ToolExecutionContext.class);
        when(ctx.getDelegatableSkillKeys()).thenReturn(catalog);
        when(ctx.getNodeId()).thenReturn("n1");
        TaskNode parent = new TaskNode();
        parent.setNodeId("n1");
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(parent));
        when(ctx.getGraph()).thenReturn(graph);
        return ToolExecutionContexts.toSpring(ctx);
    }
}
