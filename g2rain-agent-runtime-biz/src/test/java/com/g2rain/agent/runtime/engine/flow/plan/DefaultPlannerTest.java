package com.g2rain.agent.runtime.engine.flow.plan;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.ExecutionMode;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.plan.PlanStep;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnDecision;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.event.StepEvents;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultPlanner} 指定技能与默认筛选验收。
 *
 * @author alpha
 * @since 2026/11/23
 */
class DefaultPlannerTest {

    private SkillSelector skillSelector;
    private PlanDrafter planDrafter;
    private DefaultPlanner planner;

    @BeforeEach
    void setUp() {
        skillSelector = mock(SkillSelector.class);
        planDrafter = mock(PlanDrafter.class);
        StepEvents stepEvents = mock(StepEvents.class);
        when(stepEvents.start(any(), anyString())).thenReturn("plan-step");
        planner = new DefaultPlanner(skillSelector, planDrafter, stepEvents, new RuntimeProperties());
    }

    @Test
    void forcedSkill_skipsSelector_andBuildsSingleReactNode() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setSkillKey("cms.write");
        request.setUserInput("删分类");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        task.setGoalSummary("删分类");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "task-1", 1L, null, 0L));
        when(turn.graph()).thenReturn(new TaskGraph());

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(reactSkill("cms.read"), reactSkill("cms.write")));

        planner.plan(ctx);

        verify(skillSelector, never()).select(any(), any(), any());
        verify(planDrafter, never()).draft(any(), any(), any(), any());
        ArgumentCaptor<TaskGraph> graphCaptor = ArgumentCaptor.forClass(TaskGraph.class);
        verify(turn).plan(graphCaptor.capture());
        ArgumentCaptor<String> focusCaptor = ArgumentCaptor.forClass(String.class);
        verify(turn).focus(focusCaptor.capture());
        assertThat(graphCaptor.getValue().getNodes()).hasSize(1);
        assertThat(graphCaptor.getValue().getNodes().getFirst().getSkillKey()).isEqualTo("cms.write");
        assertThat(focusCaptor.getValue()).isEqualTo(graphCaptor.getValue().getNodes().getFirst().getNodeId());
        assertThat(ctx.isFailed()).isFalse();
    }

    @Test
    void forcedSkill_capturedOnPlannedGraph() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setSkillKey("cms.write");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "task-1", 1L, null, 0L));

        TaskGraph[] captured = new TaskGraph[1];
        org.mockito.Mockito.doAnswer(invocation -> {
            captured[0] = invocation.getArgument(0);
            when(turn.graph()).thenReturn(captured[0]);
            return null;
        }).when(turn).plan(any(TaskGraph.class));

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(reactSkill("cms.read"), reactSkill("cms.write")));

        planner.plan(ctx);

        assertThat(captured[0]).isNotNull();
        assertThat(captured[0].getNodes()).hasSize(1);
        TaskNode node = captured[0].getNodes().getFirst();
        assertThat(node.getSkillKey()).isEqualTo("cms.write");
    }

    @Test
    void withoutSkillKey_usesSelector() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setUserInput("查标签");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        task.setGoalSummary("查标签");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "task-1", 1L, null, 0L));
        when(turn.graph()).thenReturn(new TaskGraph());

        SkillItem selected = new SkillItem("cms.read", "读");
        when(skillSelector.select(any(), any(), any())).thenReturn(SkillSelector.Selection.of(List.of(selected)));

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(reactSkill("cms.read"), reactSkill("cms.write")));

        planner.plan(ctx);

        verify(skillSelector).select(any(), any(), any());
        assertThat(ctx.isFailed()).isFalse();
    }

    @Test
    void continueTask_skipsPlanning_evenWithSkillKey() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setSkillKey("cms.write");

        TurnScope turn = mock(TurnScope.class);
        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.CONTINUE_TASK, null));
        ctx.setSkills(List.of(reactSkill("cms.write")));

        planner.plan(ctx);

        verify(skillSelector, never()).select(any(), any(), any());
        verify(turn, never()).plan(any());
    }

    @Test
    void noCandidate_plansNodeWithoutSkill() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setUserInput("查公开资料");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        task.setGoalSummary("查公开资料");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.graph()).thenReturn(new TaskGraph());
        when(skillSelector.select(any(), any(), any())).thenReturn(SkillSelector.Selection.of(List.of()));

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(reactSkill("cms.read")));

        planner.plan(ctx);

        assertThat(ctx.isFailed()).isFalse();
        verify(planDrafter, never()).draft(any(), any(), any(), any());
        ArgumentCaptor<TaskGraph> graphCaptor = ArgumentCaptor.forClass(TaskGraph.class);
        verify(turn).plan(graphCaptor.capture());
        TaskNode node = graphCaptor.getValue().getNodes().getFirst();
        assertThat(graphCaptor.getValue().getNodes()).hasSize(1);
        assertThat(node.getSkillKey()).isNull();
        assertThat(node.getObjective()).isEqualTo("查公开资料");
    }

    /** 单候选但还要用通用能力：交给模型出图，不走单节点捷径。 */
    @Test
    void singleSkillWithCapabilities_usesDrafter() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setUserInput("对比内部与公开资料");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        task.setGoalSummary("对比内部与公开资料");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.graph()).thenReturn(new TaskGraph());
        when(skillSelector.select(any(), any(), any()))
            .thenReturn(new SkillSelector.Selection(List.of(new SkillItem("cms.read", "读")), true));
        when(planDrafter.draft(any(), any(), any(), any())).thenReturn(List.of(
            new PlanStep("n1", "查内部资料", "查到内部资料", "cms.read", List.of(), null),
            new PlanStep("n2", "查公开资料", "查到公开资料", null, List.of("n1"), null)
        ));

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(reactSkill("cms.read")));

        planner.plan(ctx);

        assertThat(ctx.isFailed()).isFalse();
        ArgumentCaptor<TaskGraph> graphCaptor = ArgumentCaptor.forClass(TaskGraph.class);
        verify(turn).plan(graphCaptor.capture());
        assertThat(graphCaptor.getValue().getNodes()).extracting(TaskNode::getSkillKey)
            .containsExactly("cms.read", null);
    }

    @Test
    void forcedSkillMissing_fails() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setSkillKey("cms.missing");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "task-1", 1L, null, 0L));

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(reactSkill("cms.read")));

        planner.plan(ctx);

        assertThat(ctx.isFailed()).isTrue();
        verify(turn, never()).plan(any());
    }

    @Test
    void emptySteps_failsWithoutPlan() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setUserInput("办不到");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        task.setGoalSummary("办不到");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "task-1", 1L, null, 0L));
        when(skillSelector.select(any(), any(), any()))
            .thenReturn(SkillSelector.Selection.of(List.of(new SkillItem("cms.read", "读"))));
        when(planDrafter.draft(any(), any(), any(), any())).thenReturn(List.of());

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(planSkill("cms.read")));

        planner.plan(ctx);

        assertThat(ctx.isFailed()).isTrue();
        verify(turn).close(eq(TaskStatus.FAILED), anyString());
        verify(turn, never()).plan(any());
    }

    @Test
    void nullSteps_degradesFromCandidates() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setUserInput("查标签");

        TurnScope turn = mock(TurnScope.class);
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("task-1");
        task.setGoalSummary("查标签");
        when(turn.task()).thenReturn(Optional.of(task));
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "task-1", 1L, null, 0L));
        when(turn.graph()).thenReturn(new TaskGraph());
        when(skillSelector.select(any(), any(), any()))
            .thenReturn(SkillSelector.Selection.of(List.of(new SkillItem("cms.read", "读"))));
        when(planDrafter.draft(any(), any(), any(), any())).thenReturn(null);

        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(new TurnDecision(TurnMode.START_FRESH, null));
        ctx.setSkills(List.of(planSkill("cms.read")));

        planner.plan(ctx);

        assertThat(ctx.isFailed()).isFalse();
        ArgumentCaptor<TaskGraph> graphCaptor = ArgumentCaptor.forClass(TaskGraph.class);
        verify(turn).plan(graphCaptor.capture());
        assertThat(graphCaptor.getValue().getNodes()).hasSize(1);
        assertThat(graphCaptor.getValue().getNodes().getFirst().getSkillKey()).isEqualTo("cms.read");
    }

    private static Skill reactSkill(String key) {
        SkillContract contract = new SkillContract();
        contract.setMode(ExecutionMode.REACT);
        return new Skill(key, key, "desc", null, contract, null);
    }

    private static Skill planSkill(String key) {
        SkillContract contract = new SkillContract();
        contract.setMode(ExecutionMode.PLAN);
        return new Skill(key, key, "desc", null, contract, null);
    }
}
