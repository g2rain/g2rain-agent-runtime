package com.g2rain.agent.runtime.service.impl;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.TurnResult;
import com.g2rain.agent.runtime.engine.store.TurnEventLog;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.event.EventSink;
import com.g2rain.agent.runtime.event.TurnEvent;
import com.g2rain.agent.runtime.event.TurnEventType;
import com.g2rain.agent.runtime.event.TurnEvents;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.common.concurrent.ContextExecutors;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * 基于 Spring {@link SseEmitter} 的运行事件接收端。
 *
 * <p>以 traceId（本轮）或续传专用 id 维护本进程内的流连接。写出前先把事件追加到
 * {@link TurnEventLog}，SSE {@code id:} 与事件 {@code eventId} 使用 Stream entry id。
 * 发出 {@link TurnEventType#RESULT} 或 {@link TurnEventType#GONE} 后不再推帧。
 * 每条连接自带一个心跳虚拟线程：空闲满一个间隔就写一行 SSE 注释 {@code : ping}；
 * 连接收口后，心跳线程在下次醒来时退出。心跳不是事件，不占序号。
 * 本类不编排本轮业务，只投递与续传事件。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SseEventSink implements EventSink {

    /**
     * 心跳间隔未配置或非法时的默认值（毫秒）。
     */
    private static final long DEFAULT_PING_MILLIS = 15_000L;

    /**
     * 续传轮询间隔未配置或非法时的默认值（毫秒）。
     */
    private static final long DEFAULT_POLL_MILLIS = 500L;

    /**
     * 进行中的 SSE 会话表，键为流标识；只保存当前进程内仍可发送的连接。
     */
    private final ConcurrentHashMap<String, StreamSession> sessions = new ConcurrentHashMap<>();

    /**
     * 提供流超时、心跳与续传轮询配置。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 本轮事件日志：先追加再发给连接，续传从中补发与跟随。
     */
    private final TurnEventLog turnEventLog;

    /**
     * 注册一条 SSE 流：绑定 emitter，在虚拟线程中执行 callback。
     *
     * <p>首条过程提示由会话服务在锁内发布。编排异常时若尚未发出结果帧，
     * 则补一条失败结果，再 complete。</p>
     *
     * @param request  本轮请求
     * @param callback 实际跑本轮编排的函数
     * @return 已绑定生命周期回调的 {@link SseEmitter}
     */
    public SseEmitter register(TurnRequest request, Function<TurnRequest, TurnResult> callback) {
        // traceId 同时承担连接索引和事件路由键，必须在异步任务启动前固定下来。
        String streamId = RuntimeUtils.requireTraceId();
        Duration timeout = runtimeProperties.getStream().getTimeout();
        long millis = timeout.isZero() || timeout.isNegative() ? 0L : timeout.toMillis();
        SseEmitter emitter = new SseEmitter(millis);
        bind(streamId, emitter);
        // 回调在虚拟线程中执行，SSE 线程只负责连接生命周期和事件发送。
        emitter.onCompletion(() -> unbind(streamId));
        emitter.onError(_ -> unbind(streamId));
        ContextExecutors.startVirtual(() -> {
            try {
                callback.apply(request);
                complete(streamId);
            } catch (RuntimeException ex) {
                log.error("[SSE] turn failed traceId={}", streamId, ex);
                StreamSession session = sessions.get(streamId);
                if (Objects.isNull(session) || !session.ended.get()) {
                    // 尚未发出结果帧才补一条失败结果，保证客户端收到收口
                    String conversationId = request.getConversationId();
                    String text = RuntimeMessage.ERROR_GENERIC.text();
                    String errorCode = RuntimeUtils.businessCode(ex);
                    accept(TurnEvents.failed(streamId, conversationId, text, errorCode));
                }
                complete(streamId);
            } finally {
                unbind(streamId);
            }
        });
        return emitter;
    }

    /**
     * 续传订阅：校验侧已确认会话归属后调用；不加会话锁。
     *
     * <p>无进行中轮次或 Stream 不存在时发 {@link TurnEventType#GONE} 后结束；
     * 否则补发 {@code lastEventId} 之后的事件，未见 RESULT 时按 pollInterval 轮询跟随。</p>
     *
     * @param conversationId 会话 id
     * @param lastEventId    客户端最后收到的事件 id；可空表示从头
     * @return 已绑定生命周期回调的 {@link SseEmitter}
     */
    public SseEmitter subscribe(String conversationId, @Nullable String lastEventId) {
        // 续传连接用独立流标识，避免与本轮 traceId 路由冲突
        String streamId = RuntimeUtils.uuid();
        Duration timeout = runtimeProperties.getStream().getTimeout();
        long millis = timeout.isZero() || timeout.isNegative() ? 0L : timeout.toMillis();
        SseEmitter emitter = new SseEmitter(millis);
        bind(streamId, emitter);
        emitter.onCompletion(() -> unbind(streamId));
        emitter.onError(_ -> unbind(streamId));
        ContextExecutors.startVirtual(() -> {
            try {
                follow(streamId, conversationId, lastEventId);
            } finally {
                complete(streamId);
            }
        });
        return emitter;
    }

    /**
     * 先追加事件日志，再推到对应 traceId 的 SSE 连接；无会话仍保留日志。
     *
     * @param event 待推送事件
     */
    @Override
    public void accept(@NonNull TurnEvent event) {
        // 追加失败只记 warn，本条不可续传，仍尽量发给连接
        String eventId = null;
        try {
            eventId = turnEventLog.append(event);
        } catch (RuntimeException ex) {
            log.warn("[SSE] append failed traceId={} type={}", event.traceId(), event.type(), ex);
        }
        TurnEvent outbound = Strings.isBlank(eventId) ? event : event.withEventId(eventId);
        // 连接已断开：日志已写，不再触碰 emitter
        emit(event.traceId(), outbound);
    }

    /**
     * 补发与跟随：读活动轮次 → 补发 → 轮询至 RESULT / GONE / 断连。
     *
     * @param streamId       本续传连接标识
     * @param conversationId 会话 id
     * @param lastEventId    续传起点；可空
     */
    @SuppressWarnings("BusyWait")
    private void follow(String streamId, String conversationId, @Nullable String lastEventId) {
        String traceId = turnEventLog.activeTrace(conversationId);
        // 无进行中轮次或 Stream 已淘汰 → GONE
        if (Strings.isBlank(traceId) || !turnEventLog.exists(traceId)) {
            emit(streamId, TurnEvents.gone(conversationId));
            return;
        }
        String cursor = lastEventId;
        long pollMillis = pollInterval();
        while (true) {
            StreamSession session = sessions.get(streamId);
            // 客户端已断开，退出轮询
            if (Objects.isNull(session) || session.ended.get()) {
                return;
            }
            // 跟随中 Stream 消失 → GONE
            if (!turnEventLog.exists(traceId)) {
                emit(streamId, TurnEvents.gone(conversationId));
                return;
            }
            List<TurnEvent> batch = turnEventLog.after(traceId, cursor);
            boolean sawResult = false;
            for (TurnEvent event : batch) {
                // 写出失败或连接已收口则停止
                if (!emit(streamId, event)) {
                    return;
                }
                cursor = event.eventId();
                if (event.type() == TurnEventType.RESULT) {
                    sawResult = true;
                    break;
                }
            }
            // RESULT 发完即结束跟随
            if (sawResult) {
                return;
            }
            try {
                Thread.sleep(pollMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * 把事件写到指定流连接；RESULT / GONE 后收口本流。
     *
     * @param streamId 流标识
     * @param event    待发送事件
     * @return {@code true} 写出成功；连接不存在或写出失败为 {@code false}
     */
    private boolean emit(String streamId, TurnEvent event) {
        StreamSession session = sessions.get(streamId);
        if (Objects.isNull(session) || session.ended.get()) {
            return false;
        }
        try {
            // 有日志 id 用 entry id；追加失败时退回连接内序号
            String sseId = Strings.isNotBlank(event.eventId())
                ? event.eventId()
                : String.valueOf(session.sequence.incrementAndGet());
            session.lastEmit.set(System.currentTimeMillis());
            var data = SseEmitter
                .event()
                .id(sseId)
                .name(event.type().name())
                .data(event);
            session.emitter.send(data);
            // 结果帧与 GONE 都是业务流终止标记
            if (event.type() == TurnEventType.RESULT || event.type() == TurnEventType.GONE) {
                session.close();
            }
            return true;
        } catch (IOException | IllegalStateException ex) {
            drop(streamId, session, ex);
            return false;
        }
    }

    /**
     * 建立流标识到 emitter 的绑定。
     *
     * <p>空标识不建立连接，避免把无法路由的流放入全局会话表。绑定后立即启动本流的心跳线程。</p>
     *
     * @param streamId 流标识，通常为本轮 traceId 或续传专用 id
     * @param emitter  Spring SSE 发射器
     */
    private void bind(String streamId, SseEmitter emitter) {
        // 空标识无法路由，不进会话表
        if (Strings.isBlank(streamId)) {
            return;
        }

        StreamSession session = new StreamSession(emitter);
        sessions.put(streamId, session);

        ContextExecutors.startVirtual(() ->
            keepAlive(streamId, session)
        );
    }

    /**
     * 本流心跳：距上次写出满一个间隔就写一行 {@code : ping}，直到本流收口。
     *
     * <p>有数据写出会顺延下一次心跳；收口后在下次醒来时退出，不再写出。
     * 写失败按断连处理，收口后的写失败直接忽略。</p>
     *
     * @param streamId 流标识
     * @param session  所属会话
     */
    @SuppressWarnings("BusyWait")
    private void keepAlive(String streamId, StreamSession session) {
        long interval = pingInterval();
        try {
            while (!session.ended.get()) {
                long start = System.currentTimeMillis();
                long wait = interval - (start - session.lastEmit.get());
                if (wait > 0) {
                    Thread.sleep(wait);
                    continue;
                }

                session.lastEmit.set(start);
                var data = SseEmitter
                    .event()
                    .comment("ping");

                session.emitter.send(data);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalStateException ex) {
            if (!session.ended.get()) {
                drop(streamId, session, ex);
            }
        }
    }

    /**
     * 心跳间隔；零或负值按默认 15 秒。
     *
     * @return 间隔毫秒
     */
    private long pingInterval() {
        Duration interval = runtimeProperties.getStream().getPingInterval();
        return interval.isZero() || interval.isNegative() ? DEFAULT_PING_MILLIS : interval.toMillis();
    }

    /**
     * 续传轮询间隔；零或负值按默认 500 毫秒。
     *
     * @return 间隔毫秒
     */
    private long pollInterval() {
        Duration interval = runtimeProperties.getStream().getPollInterval();
        return interval.isZero() || interval.isNegative() ? DEFAULT_POLL_MILLIS : interval.toMillis();
    }

    /**
     * 写出失败：解绑并以错误结束连接。
     *
     * @param streamId 流标识
     * @param session  失败的会话
     * @param ex       写出异常
     */
    private void drop(String streamId, StreamSession session, Exception ex) {
        log.error("[SSE] emit failed traceId={}", streamId, ex);
        sessions.remove(streamId, session);
        session.close();
        try {
            session.emitter.completeWithError(ex);
        } catch (Exception ce) {
            log.error("[SSE] failed traceId={}", streamId, ce);
        }
    }

    /**
     * 移除流绑定；重复调用是安全的。
     *
     * @param streamId 流标识
     */
    private void unbind(String streamId) {
        // 空标识无绑定可清
        if (Strings.isBlank(streamId)) {
            return;
        }
        StreamSession session = sessions.remove(streamId);
        if (Objects.nonNull(session)) {
            session.close();
        }
    }

    /**
     * 主动完成一条 SSE 流并清理绑定。
     *
     * @param streamId 流标识
     */
    private void complete(String streamId) {
        StreamSession session = sessions.remove(streamId);
        // 连接已解绑则不再 complete，避免对已关闭 emitter 二次收口
        if (Objects.isNull(session)) {
            return;
        }
        session.close();
        try {
            session.emitter.complete();
        } catch (Exception ex) {
            log.error("[SSE] failed traceId={}", streamId, ex);
        }
    }

    /**
     * 单条 SSE 流会话。
     */
    private static final class StreamSession {

        /**
         * Spring SSE 发射器。
         */
        private final SseEmitter emitter;

        /**
         * 本连接已发送数据帧序号，从 1 起；仅追加失败无 eventId 时写入 SSE {@code id:}。
         */
        private final AtomicLong sequence = new AtomicLong(0);

        /**
         * 最近一次写出的毫秒时间，心跳据此判断是否空闲。
         */
        private final AtomicLong lastEmit = new AtomicLong(System.currentTimeMillis());

        /**
         * 已收口：发出结果帧或连接已结束，之后不再推帧。
         */
        private final AtomicBoolean ended = new AtomicBoolean(false);

        private StreamSession(SseEmitter emitter) {
            this.emitter = emitter;
        }

        /**
         * 收口：标记结束，之后不再推帧，心跳线程下次醒来即退出；重复调用是安全的。
         */
        private void close() {
            ended.set(true);
        }
    }
}
