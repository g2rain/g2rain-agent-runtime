package com.g2rain.agent.runtime.engine.flow.plan;

import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.plan.PlanStep;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnDecision;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PlanDrafter} 前情任务用例 P1、P2。
 *
 * @author alpha
 * @since 2026/11/22
 */
class PlanDrafterTest {

    /** P1：useContinuity 为真 → priorTasks 两项，新的在前。 */
    @Test
    void p1_priorTasks_newestFirstWhenContinuity() {
        ModelGateway gateway = mock(ModelGateway.class);
        PlanDrafter drafter = new PlanDrafter(gateway, new CapabilityCatalog(List.of()), new PromptClock());

        TaskRecord older = record("t-old", "旧目标", "旧结论", "旧原话");
        TaskRecord newer = record("t-new", "新目标", "新结论", "新原话");
        TurnContext ctx = context(new TurnDecision(TurnMode.START_WITH_CONTEXT, null),
            new Prior(List.of(older, newer), Map.of()));

        drafter.draft(ctx, List.of(new SkillItem("s1", "desc")), Map.of("s1", skill()), "goal");

        JsonNode priorTasks = captureUserJson(gateway).get("priorTasks");
        assertThat(priorTasks).isNotNull().hasSize(2);
        assertThat(priorTasks.get(0).get("goal").asString()).isEqualTo("新目标");
        assertThat(priorTasks.get(0).get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(priorTasks.get(0).get("summary").asString()).isEqualTo("新结论");
        assertThat(priorTasks.get(0).get("request").asString()).isEqualTo("新原话");
        assertThat(priorTasks.get(1).get("goal").asString()).isEqualTo("旧目标");
    }

    /** P2：useContinuity 为假 → 序列化没有 priorTasks。 */
    @Test
    void p2_priorTasks_absentWithoutContinuity() {
        ModelGateway gateway = mock(ModelGateway.class);
        PlanDrafter drafter = new PlanDrafter(gateway, new CapabilityCatalog(List.of()), new PromptClock());

        TaskRecord record = record("t1", "目标", "结论", "原话");
        TurnContext ctx = context(new TurnDecision(TurnMode.START_FRESH, null),
            new Prior(List.of(record), Map.of()));

        drafter.draft(ctx, List.of(new SkillItem("s1", "desc")), Map.of("s1", skill()), "goal");

        assertThat(captureUserJson(gateway).get("priorTasks")).isNull();
    }

    @Test
    void resolve_emptyNodes_returnsEmptyList() {
        ModelGateway gateway = mock(ModelGateway.class);
        when(gateway.chatObject(any(), any(), any(), any())).thenReturn(answer("{\"nodes\":[]}"));
        PlanDrafter drafter = new PlanDrafter(gateway, new CapabilityCatalog(List.of()), new PromptClock());
        TurnContext ctx = context(new TurnDecision(TurnMode.START_FRESH, null), new Prior(List.of(), Map.of()));

        assertThat(drafter.draft(ctx, List.of(new SkillItem("s1", "desc")), Map.of("s1", skill()), "goal"))
            .isEmpty();
    }

    @Test
    void resolve_missingNodes_returnsNull() {
        ModelGateway gateway = mock(ModelGateway.class);
        when(gateway.chatObject(any(), any(), any(), any())).thenReturn(answer("{}"));
        PlanDrafter drafter = new PlanDrafter(gateway, new CapabilityCatalog(List.of()), new PromptClock());
        TurnContext ctx = context(new TurnDecision(TurnMode.START_FRESH, null), new Prior(List.of(), Map.of()));

        assertThat(drafter.draft(ctx, List.of(new SkillItem("s1", "desc")), Map.of("s1", skill()), "goal"))
            .isNull();
    }

    /** 只用通用能力的步骤可以不带 skillKey；填了候选外的 skillKey 仍作废。 */
    @Test
    void resolve_skillKeyOptionalButMustBeCandidate() {
        ModelGateway gateway = mock(ModelGateway.class);
        PlanDrafter drafter = new PlanDrafter(gateway, new CapabilityCatalog(List.of()), new PromptClock());
        TurnContext ctx = context(new TurnDecision(TurnMode.START_FRESH, null), new Prior(List.of(), Map.of()));
        List<SkillItem> candidates = List.of(new SkillItem("s1", "desc"));

        when(gateway.chatObject(any(), any(), any(), any())).thenReturn(answer(
            "{\"nodes\":[{\"nodeId\":\"n1\",\"title\":\"查资料\",\"objective\":\"查到资料\"},"
                + "{\"nodeId\":\"n2\",\"title\":\"保存\",\"objective\":\"已保存\",\"skillKey\":\"s1\",\"dependsOn\":[\"n1\"]}]}"));
        assertThat(drafter.draft(ctx, candidates, Map.of("s1", skill()), "goal"))
            .extracting(PlanStep::skillKey).containsExactly(null, "s1");

        when(gateway.chatObject(any(), any(), any(), any())).thenReturn(answer(
            "{\"nodes\":[{\"nodeId\":\"n1\",\"title\":\"查资料\",\"objective\":\"查到资料\",\"skillKey\":\"other\"}]}"));
        assertThat(drafter.draft(ctx, candidates, Map.of("s1", skill()), "goal")).isNull();
    }

    /** 直接作答的技能带 returnDirect 标记，其余技能不出现该字段。 */
    @Test
    void returnDirect_onlyForDirectAnswerSkill() {
        ModelGateway gateway = mock(ModelGateway.class);
        PlanDrafter drafter = new PlanDrafter(gateway, new CapabilityCatalog(List.of()), new PromptClock());
        TurnContext ctx = context(new TurnDecision(TurnMode.START_FRESH, null), new Prior(List.of(), Map.of()));
        ToolSpec tool = new ToolSpec();
        tool.setReturnDirect("data.answer");
        SkillContract contract = new SkillContract();
        contract.setTools(Map.of("demo_answer", tool));
        Skill direct = new Skill("s2", "s2", "desc", "manual", contract, null);

        drafter.draft(ctx, List.of(new SkillItem("s1", "desc"), new SkillItem("s2", "desc")),
            Map.of("s1", skill(), "s2", direct), "goal");

        JsonNode skills = captureUserJson(gateway).get("skills");
        assertThat(skills.get(0).get("returnDirect")).isNull();
        assertThat(skills.get(1).get("returnDirect").asBoolean()).isTrue();
    }

    @SuppressWarnings("unchecked")
    private static Object answer(String json) {
        try {
            Class<Object> type = (Class<Object>) Class.forName(PlanDrafter.class.getName() + "$LlmPlanAnswer");
            return JsonCodecFactory.instance().str2obj(json, type);
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static JsonNode captureUserJson(ModelGateway gateway) {
        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(gateway).chatObject(any(), any(), captor.capture(), any());
        String user = captor.getValue().getMessages().get(1).getContent();
        int from = user.indexOf("<input>") + "<input>".length();
        int to = user.indexOf("</input>");
        return JsonCodecFactory.instance().str2node(user.substring(from, to).trim());
    }

    private static TurnContext context(TurnDecision decision, Prior prior) {
        TurnRequest request = new TurnRequest();
        request.setUserInput("办一件事");
        TurnScope turn = mock(TurnScope.class);
        when(turn.prior()).thenReturn(Optional.of(prior));
        when(turn.zone()).thenReturn(ZoneId.systemDefault());
        when(turn.summary()).thenReturn(Optional.empty());
        when(turn.userInputWithAttachments(any())).thenAnswer(invocation -> invocation.getArgument(0));
        TurnContext ctx = new TurnContext(request, turn);
        ctx.setDecision(decision);
        return ctx;
    }

    private static TaskRecord record(String taskId, String goal, String summary, String request) {
        return new TaskRecord(taskId, 1L, goal, TaskStatus.SUCCEEDED, summary, request, null, null,
            List.of(), List.of(), 1L);
    }

    private static Skill skill() {
        return new Skill("s1", "s1", "desc", "manual", new SkillContract(), null);
    }
}
