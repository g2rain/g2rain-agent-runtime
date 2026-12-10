package com.g2rain.agent.runtime.engine;

import com.g2rain.agent.runtime.domain.entry.EntryResult;
import com.g2rain.agent.runtime.domain.entry.RejectedReply;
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
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.i18n.RuntimeMessageRegistry;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultTurnPipeline}：入口拒答区分提示与失败。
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

        DefaultTurnPipeline pipeline = new DefaultTurnPipeline(
            entryGuard,
            mock(TurnDispatcher.class),
            mock(TaskLifecycle.class),
            mock(Hydrator.class),
            mock(Planner.class),
            mock(TaskGraphExecutor.class),
            mock(Finalizer.class),
            mock(StepEvents.class)
        );

        TurnScope turn = mock(TurnScope.class);
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "t1", 1L, "trace", 0L));
        when(turn.traceId()).thenReturn("trace");

        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        lastContext = new TurnContext(request, turn);
        return pipeline.run(lastContext);
    }

    private static void withLocale(String locale, Runnable action) {
        PrincipalContext principal = PrincipalContext.of();
        principal.setAcceptLanguage(locale);
        PrincipalContextHolder.runWith(principal, action);
    }
}
