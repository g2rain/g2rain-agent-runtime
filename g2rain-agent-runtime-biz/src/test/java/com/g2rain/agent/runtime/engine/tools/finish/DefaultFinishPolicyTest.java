package com.g2rain.agent.runtime.engine.tools.finish;

import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.guard.SourceVerifier;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.spec.SideEffect;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultFinishPolicy} 节点结束门槛验收。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultFinishPolicyTest {

    private final SourceVerifier sourceVerifier = mock(SourceVerifier.class);

    private final RuntimeStateFacade stateFacade = mock(RuntimeStateFacade.class);

    private final DefaultFinishPolicy policy = new DefaultFinishPolicy(sourceVerifier, stateFacade);

    @Test
    void nullOutput_shouldRejectMissingOutput() {
        FinishDecision decision = policy.evaluate(new FinishContext(null, mock(ToolExecutionContext.class)));

        assertFalse(decision.allowed());
        assertEquals(ModelHint.FINISH_MISSING_OUTPUT.text(), decision.reason());
    }

    @Test
    void blankOutput_shouldRejectMissingOutput() {
        FinishDecision decision = policy.evaluate(new FinishContext("   ", mock(ToolExecutionContext.class)));

        assertFalse(decision.allowed());
        assertEquals(ModelHint.FINISH_MISSING_OUTPUT.text(), decision.reason());
    }

    @Test
    void openEvidence_shouldReject() {
        EvidenceHead started = EvidenceHead.started("e1", "save", SideEffect.WRITE, null, null, null, 1, "trace");
        ToolExecutionContext execution = execution(List.of(started));

        FinishDecision decision = policy.evaluate(new FinishContext("已完成", execution));
        assertFalse(decision.allowed());
        assertEquals(ModelHint.FINISH_OPEN_EVIDENCE.text(), decision.reason());
    }

    @Test
    void missingRequiredOutput_shouldReject() {
        SkillContract contract = new SkillContract();
        contract.getOutputs().put("articleId", new OutputSpec());
        ToolExecutionContext execution = execution(List.of());
        when(execution.contract()).thenReturn(contract);

        FinishDecision decision = policy.evaluate(new FinishContext("已完成", execution));
        assertFalse(decision.allowed());
        assertEquals(ModelHint.FINISH_OUTPUT_REQUIRED.text("key", "articleId"), decision.reason());
    }

    @Test
    void targetNotDone_shouldReject() {
        ToolExecutionContext execution = execution(List.of());
        when(execution.getTarget()).thenReturn("publish");

        FinishDecision decision = policy.evaluate(new FinishContext("已完成", execution));
        assertFalse(decision.allowed());
        assertEquals(ModelHint.FINISH_NEED_TARGET.text("tool", "publish"), decision.reason());
    }

    @Test
    void targetDone_shouldAllow() {
        EvidenceHead done = EvidenceHead.indexed("e1", "publish", EvidenceStatus.SUCCESS, true, null);
        ToolExecutionContext execution = execution(List.of(done));
        when(execution.getTarget()).thenReturn("publish");

        FinishDecision decision = policy.evaluate(new FinishContext("已完成", execution));
        assertTrue(decision.allowed());
        assertNull(decision.reason());
    }

    @Test
    void noTargetExpectsBusiness_shouldReject() {
        ToolExecutionContext execution = execution(List.of());
        when(execution.expectsBusinessTools()).thenReturn(true);

        FinishDecision decision = policy.evaluate(new FinishContext("已完成", execution));
        assertFalse(decision.allowed());
        assertEquals(ModelHint.FINISH_NEED_BUSINESS.text(), decision.reason());
    }

    @Test
    void ready_shouldAllow() {
        FinishDecision decision = policy.evaluate(new FinishContext("已完成", execution(List.of())));

        assertTrue(decision.allowed());
        assertNull(decision.reason());
    }

    private static ToolExecutionContext execution(List<EvidenceHead> evidence) {
        NodeScope node = mock(NodeScope.class);
        when(node.evidence()).thenReturn(evidence);
        when(node.outputs()).thenReturn(Map.of());
        ToolExecutionContext execution = mock(ToolExecutionContext.class);
        when(execution.scope()).thenReturn(node);
        when(execution.contract()).thenReturn(null);
        when(execution.getTarget()).thenReturn(null);
        when(execution.expectsBusinessTools()).thenReturn(false);
        when(execution.getNodeId()).thenReturn("n1");
        when(execution.getGraph()).thenReturn(new TaskGraph());
        return execution;
    }
}
