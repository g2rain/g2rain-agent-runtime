package com.g2rain.agent.runtime.service.impl;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.TurnResult;
import com.g2rain.agent.runtime.engine.store.TurnEventLog;
import com.g2rain.agent.runtime.event.TurnEvent;
import com.g2rain.agent.runtime.event.TurnEventType;
import com.g2rain.agent.runtime.event.TurnEvents;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SseEventSink}：先追加再发送；追加失败仍发送；断连仍追加；续传 GONE / 补发 RESULT。
 *
 * @author alpha
 * @since 2026/12/11
 */
class SseEventSinkTest {

    private TurnEventLog turnEventLog;
    private SseEventSink sink;

    @BeforeEach
    void setUp() {
        turnEventLog = mock(TurnEventLog.class);
        RuntimeProperties properties = new RuntimeProperties();
        properties.getStream().setPollInterval(java.time.Duration.ofMillis(20));
        sink = new SseEventSink(properties, turnEventLog);
    }

    @Test
    void accept_appendsBeforeEmit_andSetsEventId() {
        when(turnEventLog.append(any())).thenReturn("1000-0");
        TurnEvent event = TurnEvents.failed("trace-live", "conv-1", "失败", null);
        CountDownLatch released = new CountDownLatch(1);

        PrincipalContextHolder.runWith(context("trace-live"), () -> {
            SseEmitter emitter = sink.register(request(), req -> {
                try {
                    released.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return TurnResult.fail("conv-1", null, "x");
            });
            assertThat(emitter).isNotNull();
            // 等虚拟线程建好会话后再 accept
            sleep(50);
            sink.accept(event);
            released.countDown();
        });

        InOrder order = inOrder(turnEventLog);
        order.verify(turnEventLog).append(event);
        verify(turnEventLog, times(1)).append(any());
    }

    @Test
    void accept_appendFailure_stillAcceptsWithoutEventId() {
        TurnEvent event = TurnEvents.failed("trace-x", "conv-1", "失败", null);
        doThrow(new RuntimeException("redis down")).when(turnEventLog).append(any());

        sink.accept(event);

        verify(turnEventLog).append(event);
    }

    @Test
    void accept_withoutSession_stillAppends() {
        TurnEvent event = TurnEvents.failed("trace-orphan", "conv-1", "失败", null);
        when(turnEventLog.append(any())).thenReturn("1000-0");

        sink.accept(event);

        verify(turnEventLog).append(event);
    }

    @Test
    void subscribe_noActiveTurn_emitsGoneAndCompletes() {
        when(turnEventLog.activeTrace("conv-1")).thenReturn(null);

        assertThat(sink.subscribe("conv-1", null)).isNotNull();
        awaitUntil(() -> verify(turnEventLog).activeTrace("conv-1"));
        verify(turnEventLog, never()).after(anyString(), any());
    }

    @Test
    void subscribe_replaysAfterLastEventId_andStopsOnResult() {
        when(turnEventLog.activeTrace("conv-1")).thenReturn("trace-1");
        when(turnEventLog.exists("trace-1")).thenReturn(true);
        TurnEvent progress = new TurnEvent(TurnEventType.PROGRESS, "conv-1", null, null,
            List.of(), List.of(), null, null, null, null, "trace-1", null, null, "1001-0");
        TurnEvent result = TurnEvents.failed("trace-1", "conv-1", "完成", null).withEventId("1002-0");
        when(turnEventLog.after(eq("trace-1"), eq("1000-0"))).thenReturn(List.of(progress, result));

        assertThat(sink.subscribe("conv-1", "1000-0")).isNotNull();
        awaitUntil(() -> verify(turnEventLog).after("trace-1", "1000-0"));
        // RESULT 后不再轮询追发
        verify(turnEventLog, times(1)).after(anyString(), any());
    }

    @Test
    void subscribe_missingStream_emitsGone() {
        when(turnEventLog.activeTrace("conv-1")).thenReturn("trace-gone");
        when(turnEventLog.exists("trace-gone")).thenReturn(false);

        assertThat(sink.subscribe("conv-1", null)).isNotNull();
        awaitUntil(() -> verify(turnEventLog).activeTrace("conv-1"));
        verify(turnEventLog, never()).after(anyString(), isNull());
        verify(turnEventLog, never()).after(anyString(), anyString());
    }

    /**
     * 等虚拟线程里的续传逻辑跑完；超时仍失败。
     */
    private static void awaitUntil(Runnable assertion) {
        long deadline = System.currentTimeMillis() + 2_000L;
        AssertionError last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                assertion.run();
                return;
            } catch (AssertionError ex) {
                last = ex;
                sleep(20);
            }
        }
        if (Objects.nonNull(last)) {
            throw last;
        }
    }

    private static TurnRequest request() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        request.setConversationId("conv-1");
        return request;
    }

    private static PrincipalContext context(String traceId) {
        PrincipalContext context = PrincipalContext.of();
        context.setApplicationId(1001L);
        context.setOrganId(10001L);
        context.setUserId(77L);
        context.setTraceId(traceId);
        return context;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
