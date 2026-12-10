package com.g2rain.agent.runtime.engine.flow.decision;

import com.g2rain.agent.runtime.domain.decision.AgentSelection;
import com.g2rain.agent.runtime.domain.decision.IntentResult;
import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.entry.EntryResult;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnStatus;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnDecision;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultAgentResolver}：显式、意图、唯一启用与跳过任务。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultAgentResolverTest {

    private AgentCatalog catalog;
    private DefaultAgentResolver resolver;

    @BeforeEach
    void setUp() {
        catalog = mock(AgentCatalog.class);
        resolver = new DefaultAgentResolver(catalog);
    }

    /**
     * 显式 agentId：绑定启用画像。
     */
    @Test
    void route_explicitActive_binds() {
        AgentSelection agent = AgentSelection.of(3L, "助手", "简介");
        when(catalog.findActiveById(3L)).thenReturn(agent);
        TurnContext ctx = context(null);

        resolver.route(ctx, EntryResult.accept(3L), new TurnDecision(TurnMode.START_FRESH, null));

        assertThat(ctx.isFailed()).isFalse();
        assertThat(ctx.getAgentSelection()).isSameAs(agent);
        assertThat(ctx.getDecision().agent()).isSameAs(agent);
    }

    /**
     * 显式 agentId 未启用：失败。
     */
    @Test
    void route_explicitMissing_fails() {
        when(catalog.findActiveById(9L)).thenReturn(null);
        TurnContext ctx = context(null);

        resolver.route(ctx, EntryResult.accept(9L), new TurnDecision(TurnMode.START_FRESH, null));

        assertThat(ctx.isFailed()).isTrue();
        assertThat(ctx.getResult().getStatus()).isEqualTo(TurnStatus.FAILED);
        assertThat(ctx.getResult().getContent()).isEqualTo(RuntimeMessage.AGENT_MISSING.text());
        assertThat(ctx.getDecision().mode()).isEqualTo(TurnMode.REPLY_ONLY);
    }

    /**
     * 选人模式且意图命中候选：绑定意图人选。
     */
    @Test
    void route_intentPick_binds() {
        AgentSelection agent = AgentSelection.of(5L, "客服", "简介");
        when(catalog.findActiveById(5L)).thenReturn(agent);
        TurnContext ctx = context(null);
        IntentResult intent = new IntentResult();
        intent.setMode(TurnMode.START_FRESH);
        intent.setAgentId(5L);
        ctx.setIntentResult(intent);

        resolver.route(ctx, EntryResult.accept(null), new TurnDecision(TurnMode.START_FRESH, null));

        assertThat(ctx.getAgentSelection()).isSameAs(agent);
        assertThat(ctx.getDecision().agent()).isSameAs(agent);
    }

    /**
     * 租户唯一启用 Agent：绑定该画像。
     */
    @Test
    void route_soleActive_binds() {
        AgentSelection sole = AgentSelection.of(11L, "唯一", "简介");
        when(catalog.listActive()).thenReturn(List.of(sole));
        TurnContext ctx = context(null);

        resolver.route(ctx, EntryResult.accept(null), new TurnDecision(TurnMode.START_FRESH, null));

        assertThat(ctx.getAgentSelection()).isSameAs(sole);
        assertThat(ctx.getDecision().agent()).isSameAs(sole);
    }

    /**
     * 续跑锁任务 Agent：沿用任务绑定。
     */
    @Test
    void route_continueTask_usesBoundAgent() {
        AgentSelection agent = AgentSelection.of(8L, "续跑", "简介");
        when(catalog.findActiveById(8L)).thenReturn(agent);
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setStatus(TaskStatus.RUNNING);
        meta.setAgentId(8L);
        TurnContext ctx = context(meta);

        resolver.route(ctx, EntryResult.accept(null), new TurnDecision(TurnMode.CONTINUE_TASK, null));

        assertThat(ctx.getAgentSelection()).isSameAs(agent);
        assertThat(ctx.getDecision().agent()).isSameAs(agent);
    }

    /**
     * 仅回复：不查目录、不改失败标记。
     */
    @Test
    void route_replyOnly_skipsBinding() {
        TurnContext ctx = context(null);

        resolver.route(ctx, EntryResult.accept(null), new TurnDecision(TurnMode.REPLY_ONLY, null));

        assertThat(ctx.isFailed()).isFalse();
        assertThat(ctx.getAgentSelection()).isNull();
        assertThat(ctx.getDecision().mode()).isEqualTo(TurnMode.REPLY_ONLY);
        assertThat(ctx.getDecision().agent()).isNull();
    }

    /**
     * 无可用人选：DONE 且文案为无人承接。
     */
    @Test
    void route_noneAvailable_done() {
        when(catalog.listActive()).thenReturn(List.of());
        TurnContext ctx = context(null);

        resolver.route(ctx, EntryResult.accept(null), new TurnDecision(TurnMode.START_FRESH, null));

        assertThat(ctx.isFailed()).isTrue();
        assertThat(ctx.getResult().getStatus()).isEqualTo(TurnStatus.DONE);
        assertThat(ctx.getResult().getContent()).isEqualTo(RuntimeMessage.AGENT_NONE.text());
    }

    private static TurnContext context(TaskMetadata meta) {
        ConversationFence fence = new ConversationFence("c1", "u1",
            meta == null ? null : meta.getTaskId(), 1L, "trace", 1L);
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            meta, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setConversationId("c1");
        return new TurnContext(request, turn);
    }
}
