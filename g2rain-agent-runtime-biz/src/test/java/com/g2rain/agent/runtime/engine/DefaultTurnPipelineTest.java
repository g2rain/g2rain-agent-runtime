package com.g2rain.agent.runtime.engine;

import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.entry.EntryResult;
import com.g2rain.agent.runtime.domain.entry.RejectedReply;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.TurnStatus;
import com.g2rain.agent.runtime.engine.flow.decision.TurnDispatcher;
import com.g2rain.agent.runtime.engine.flow.entry.TurnEntryGuard;
import com.g2rain.agent.runtime.engine.flow.execute.TaskGraphExecutor;
import com.g2rain.agent.runtime.engine.flow.finalize.Finalizer;
import com.g2rain.agent.runtime.engine.flow.hydrate.Hydrator;
import com.g2rain.agent.runtime.engine.flow.lifecycle.TaskLifecycle;
import com.g2rain.agent.runtime.engine.flow.plan.Planner;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.i18n.RuntimeMessageRegistry;
import com.g2rain.agent.runtime.support.FailureCategory;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultTurnPipeline}：拒答、正常执行与失败收尾。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultTurnPipelineTest {

    /**
     * 「没有待处理事项」为提示：DONE 且不置失败；其它拒答为 FAILED。
     */
    @Test
    void reject_nothingPending_isDone_otherIsFailed() {
        assertNothingPendingDoneOtherFailed();
    }

    /**
     * 非中文语言环境再跑：注册英文译文、请求语言 en-US。
     */
    @Test
    void reject_nothingPending_isDone_otherIsFailed_enUs() {
        RuntimeMessageRegistry.put(RuntimeMessage.NOTHING_PENDING.code(), "en-US", "Nothing pending.");
        RuntimeMessageRegistry.put(RuntimeMessage.ACTION_MISSING.code(), "en-US", "Please choose an action.");
        withLocale("en-US", this::assertNothingPendingDoneOtherFailed);
    }

    /**
     * 入口通过且仅回复：走决策后收口，不建任务、不构图、不执行。
     */
    @Test
    void run_replyOnly_finalizesWithoutTaskStages() {
        TurnEntryGuard entryGuard = mock(TurnEntryGuard.class);
        when(entryGuard.guard(any())).thenReturn(EntryResult.accept(null));

        TurnDispatcher dispatcher = mock(TurnDispatcher.class);
        when(dispatcher.decide(any(), any())).thenReturn(new TurnDecision(TurnMode.REPLY_ONLY, null));

        TaskLifecycle lifecycle = mock(TaskLifecycle.class);
        Hydrator hydrator = mock(Hydrator.class);
        Planner planner = mock(Planner.class);
        TaskGraphExecutor executor = mock(TaskGraphExecutor.class);

        Finalizer finalizer = mock(Finalizer.class);
        when(finalizer.finalize(any())).thenAnswer(inv -> {
            TurnContext ctx = inv.getArgument(0);
            TurnResult done = TurnResult.done("c1", null, "仅回复");
            ctx.setResult(done);
            return done;
        });

        DefaultTurnPipeline pipeline = pipeline(entryGuard, dispatcher, lifecycle, hydrator, planner, executor, finalizer);
        TurnContext ctx = context();

        TurnResult result = pipeline.run(ctx);

        assertThat(result.getStatus()).isEqualTo(TurnStatus.DONE);
        assertThat(result.getContent()).isEqualTo("仅回复");
        assertThat(ctx.getDecision().mode().skipsTask()).isTrue();
        verify(lifecycle, never()).prepare(any());
        verify(hydrator, never()).hydrate(any());
        verify(planner, never()).plan(any());
        verify(executor, never()).execute(any());
        verify(finalizer).finalize(ctx);
    }

    /**
     * 描述阶段没有看图模型：按分类文案失败，不再进入决策。
     */
    @Test
    void describe_mediaModelMissing_failsWithCategoryText() {
        TurnEntryGuard entryGuard = mock(TurnEntryGuard.class);
        when(entryGuard.guard(any())).thenReturn(EntryResult.accept(null));
        TurnMediaSupport media = mock(TurnMediaSupport.class);
        doThrow(new BusinessException(RuntimeErrorCode.MEDIA_MODEL_MISSING)).when(media).describeNewAttachments(any());
        TurnDispatcher dispatcher = mock(TurnDispatcher.class);
        Finalizer finalizer = mock(Finalizer.class);
        when(finalizer.finalize(any())).thenAnswer(invocation -> invocation.getArgument(0, TurnContext.class).getResult());

        DefaultTurnPipeline pipeline = new DefaultTurnPipeline(
            entryGuard, dispatcher, mock(TaskLifecycle.class), mock(Hydrator.class), mock(Planner.class),
            mock(TaskGraphExecutor.class), finalizer, mock(StepEvents.class), media
        );

        TurnScope turn = mock(TurnScope.class);
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", null, 1L, "trace", 0L));
        when(turn.task()).thenReturn(Optional.empty());
        TurnRequest request = new TurnRequest();
        request.setConversationId("c1");
        TurnContext ctx = new TurnContext(request, turn);

        TurnResult result = pipeline.run(ctx);

        assertThat(ctx.isFailed()).isTrue();
        assertThat(result.getContent()).isEqualTo(FailureCategory.MEDIA_MODEL_MISSING.text());
        verify(dispatcher, never()).decide(any(), any());
    }

    /**
     * 阶段抛错：置失败、abort，并由收口返回失败回执。
     */
    @Test
    void run_stageThrows_marksFailedAndFinalizes() {
        TurnEntryGuard entryGuard = mock(TurnEntryGuard.class);
        when(entryGuard.guard(any())).thenReturn(EntryResult.accept(null));

        TurnDispatcher dispatcher = mock(TurnDispatcher.class);
        when(dispatcher.decide(any(), any())).thenReturn(new TurnDecision(TurnMode.START_FRESH, null));

        TaskLifecycle lifecycle = mock(TaskLifecycle.class);
        doThrow(new IllegalStateException("boom")).when(lifecycle).prepare(any());

        Finalizer finalizer = mock(Finalizer.class);
        when(finalizer.finalize(any())).thenAnswer(inv -> {
            TurnContext ctx = inv.getArgument(0);
            return ctx.getResult();
        });

        DefaultTurnPipeline pipeline = pipeline(
            entryGuard, dispatcher, lifecycle, mock(Hydrator.class), mock(Planner.class),
            mock(TaskGraphExecutor.class), finalizer
        );
        TurnContext ctx = context();

        TurnResult result = pipeline.run(ctx);

        assertThat(ctx.isFailed()).isTrue();
        assertThat(result.getStatus()).isEqualTo(TurnStatus.FAILED);
        assertThat(result.getContent()).isNotBlank();
        verify(finalizer).finalize(ctx);
    }

    /**
     * 正常执行：决策后依次准备、装载、规划、执行，再收口。
     */
    @Test
    void run_startFresh_runsAllStagesThenFinalizes() {
        TurnEntryGuard entryGuard = mock(TurnEntryGuard.class);
        when(entryGuard.guard(any())).thenReturn(EntryResult.accept(null));

        TurnDispatcher dispatcher = mock(TurnDispatcher.class);
        when(dispatcher.decide(any(), any())).thenReturn(new TurnDecision(TurnMode.START_FRESH, null));

        TaskLifecycle lifecycle = mock(TaskLifecycle.class);
        Hydrator hydrator = mock(Hydrator.class);
        Planner planner = mock(Planner.class);
        TaskGraphExecutor executor = mock(TaskGraphExecutor.class);
        doAnswer(inv -> null).when(lifecycle).prepare(any());
        doAnswer(inv -> null).when(hydrator).hydrate(any());
        doAnswer(inv -> null).when(planner).plan(any());
        doAnswer(inv -> null).when(executor).execute(any());

        Finalizer finalizer = mock(Finalizer.class);
        when(finalizer.finalize(any())).thenAnswer(inv -> {
            TurnContext ctx = inv.getArgument(0);
            TurnResult done = TurnResult.done("c1", null, "完成");
            ctx.setResult(done);
            return done;
        });

        DefaultTurnPipeline pipeline = pipeline(entryGuard, dispatcher, lifecycle, hydrator, planner, executor, finalizer);
        TurnContext ctx = context();

        TurnResult result = pipeline.run(ctx);

        assertThat(result.getStatus()).isEqualTo(TurnStatus.DONE);
        assertThat(result.getContent()).isEqualTo("完成");
        verify(lifecycle).prepare(ctx);
        verify(hydrator).hydrate(ctx);
        verify(planner).plan(ctx);
        verify(executor).execute(ctx);
        verify(finalizer).finalize(ctx);
    }

    private void assertNothingPendingDoneOtherFailed() {
        TurnResult notice = runRejected(RejectedReply.notice("c1", "t1", RuntimeMessage.NOTHING_PENDING.text()));
        assertThat(notice.getStatus()).isEqualTo(TurnStatus.DONE);
        assertThat(notice.getContent()).isEqualTo(RuntimeMessage.NOTHING_PENDING.text());

        TurnContext noticeCtx = lastContext;
        assertThat(noticeCtx.isFailed()).isFalse();

        TurnResult failed = runRejected(RejectedReply.failed("c1", "t1", RuntimeMessage.ACTION_MISSING.text()));
        assertThat(failed.getStatus()).isEqualTo(TurnStatus.FAILED);

        TurnContext failedCtx = lastContext;
        assertThat(failedCtx.isFailed()).isTrue();
    }

    private TurnContext lastContext;

    private TurnResult runRejected(RejectedReply rejected) {
        TurnEntryGuard entryGuard = mock(TurnEntryGuard.class);
        when(entryGuard.guard(any())).thenReturn(EntryResult.reject(rejected));

        DefaultTurnPipeline pipeline = pipeline(
            entryGuard, mock(TurnDispatcher.class), mock(TaskLifecycle.class), mock(Hydrator.class),
            mock(Planner.class), mock(TaskGraphExecutor.class), mock(Finalizer.class)
        );

        TurnScope turn = mock(TurnScope.class);
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "t1", 1L, "trace", 0L));
        when(turn.traceId()).thenReturn("trace");

        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        lastContext = new TurnContext(request, turn);
        return pipeline.run(lastContext);
    }

    private static DefaultTurnPipeline pipeline(TurnEntryGuard entryGuard, TurnDispatcher dispatcher,
                                                TaskLifecycle lifecycle, Hydrator hydrator, Planner planner,
                                                TaskGraphExecutor executor, Finalizer finalizer) {
        return new DefaultTurnPipeline(
            entryGuard, dispatcher, lifecycle, hydrator, planner, executor, finalizer, mock(StepEvents.class),
            mock(com.g2rain.agent.runtime.engine.media.TurnMediaSupport.class)
        );
    }

    private static TurnContext context() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 1L, "trace", 1L);
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setConversationId("c1");
        return new TurnContext(request, turn);
    }

    private static void withLocale(String locale, Runnable action) {
        PrincipalContext principal = PrincipalContext.of();
        principal.setAcceptLanguage(locale);
        PrincipalContextHolder.runWith(principal, action);
    }
}
