package com.g2rain.agent.runtime.engine.tools.builtin;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.finish.NodeFinisher;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ControlBuiltinTools#approval}：按便签申请，无需工具名。
 *
 * @author alpha
 * @since 2026/12/11
 */
class ControlBuiltinToolsApprovalTest {

    @Test
    void approval_withoutNote_rejectsNotGated() {
        Map<String, Object> notes = new HashMap<>();
        NodeScope scope = HaltResolverTest.scope(notes, java.util.List.of());
        ToolExecutionContext ctx = context(scope);
        ControlBuiltinTools tools = tools();
        ToolContext toolContext = new ToolContext(Map.of(ToolExecutionContexts.SPRING_ATTR, ctx));

        ToolRejectedException ex = assertThrows(ToolRejectedException.class,
            () -> tools.approval("将改订单地址", toolContext));
        assertEquals(RuntimeErrorCode.APPROVAL_NOT_GATED, ex.error());
        assertEquals(ModelHint.NEXT_CALL_WRITE.text(), ex.next());
    }

    @Test
    void approval_withNote_appliesWithoutToolName() {
        PendingAction gated = new PendingAction("call-1", "save",
            JsonNodeFactory.instance.objectNode().put("id", 1));
        Map<String, Object> notes = new HashMap<>();
        notes.put(NodeNote.GATED_WRITE.wire(), gated);
        NodeScope scope = HaltResolverTest.scope(notes, java.util.List.of());
        ToolExecutionContext ctx = context(scope);
        when(ctx.getNodeStatus()).thenReturn(NodeStatus.SUSPENDED);
        ControlBuiltinTools tools = tools();
        ToolContext toolContext = new ToolContext(Map.of(ToolExecutionContexts.SPRING_ATTR, ctx));

        ControlBuiltinTools.NodeActionResult result = tools.approval("将改订单地址", toolContext);

        assertEquals(NodeStatus.SUSPENDED.name(), result.nodeStatus());
        assertEquals("将改订单地址", result.message());
        verify(ctx).applyApproval("将改订单地址", gated);
        assertEquals(null, notes.get(NodeNote.GATED_WRITE.wire()));
    }

    private static ControlBuiltinTools tools() {
        return new ControlBuiltinTools(mock(NodeFinisher.class), mock(RuntimeProperties.class),
            mock(EvidenceReader.class));
    }

    private static ToolExecutionContext context(NodeScope scope) {
        ToolExecutionContext ctx = mock(ToolExecutionContext.class);
        when(ctx.scope()).thenReturn(scope);
        when(ctx.getNodeStatus()).thenReturn(NodeStatus.RUNNING);
        TurnScope turn = mock(TurnScope.class);
        when(turn.resumed()).thenReturn(Optional.empty());
        GraphFrame frame = mock(GraphFrame.class);
        when(frame.turn()).thenReturn(turn);
        when(ctx.getFrame()).thenReturn(frame);
        return ctx;
    }
}
