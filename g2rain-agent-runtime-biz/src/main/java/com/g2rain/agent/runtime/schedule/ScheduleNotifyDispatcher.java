package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.enums.NotifyChannel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Objects;

/**
 * 把执行结束事件按渠道交给已注册的 {@link ScheduleNotifier}。
 * <p>
 * 同一渠道有两个实现时启动失败。某个渠道没有实现，或某一次发送失败，不影响其他渠道。
 * 第一期可以没有任何实现。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
@Slf4j
@Component
public class ScheduleNotifyDispatcher {

    /**
     * 渠道到实现的对照。构造完成后不再改。
     */
    private final EnumMap<NotifyChannel, ScheduleNotifier> notifiers;

    /**
     * 按渠道建表。同一渠道重复则拒绝启动。
     *
     * @param notifiers 容器中的渠道实现；可以是空列表
     */
    public ScheduleNotifyDispatcher(List<ScheduleNotifier> notifiers) {
        EnumMap<NotifyChannel, ScheduleNotifier> mapped = new EnumMap<>(NotifyChannel.class);
        for (ScheduleNotifier notifier : notifiers) {
            // 后放入的不能覆盖先放入的，重复说明装配错了
            ScheduleNotifier existing = mapped.putIfAbsent(notifier.channel(), notifier);
            if (Objects.nonNull(existing)) {
                throw new IllegalStateException("duplicate ScheduleNotifier for channel " + notifier.channel());
            }
        }
        this.notifiers = mapped;
    }

    /**
     * 监听执行结束，按事件上的渠道逐个发送。
     *
     * @param event 执行结束事件
     */
    @EventListener
    public void onFinished(ScheduleRunFinished event) {
        event.channels().forEach(channel -> dispatch(channel, event));
    }

    /**
     * 单个渠道：没有实现记调试日志；发送失败记警告后继续。
     *
     * @param channel 渠道
     * @param event   执行结束事件
     */
    private void dispatch(NotifyChannel channel, ScheduleRunFinished event) {
        ScheduleNotifier notifier = notifiers.get(channel);
        if (Objects.isNull(notifier)) {
            // 第一期通常没有实现，事件照发、这里只记一笔
            log.debug("schedule notifier missing channel={}", channel);
            return;
        }
        try {
            notifier.notify(event);
        } catch (Exception ex) {
            // 一个渠道失败不影响同一事件的其他渠道
            log.warn("schedule notify failed channel={} runId={}", channel, event.runId(), ex);
        }
    }
}
