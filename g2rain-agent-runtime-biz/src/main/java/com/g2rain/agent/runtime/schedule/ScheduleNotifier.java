package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.enums.NotifyChannel;

/**
 * 定时执行结束通知渠道。
 * <p>
 * 第一期无实现；接入渠道时只加本接口实现与配置，不动执行主流程。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
public interface ScheduleNotifier {

    /**
     * 本实现负责的渠道。
     *
     * @return 通知渠道
     */
    NotifyChannel channel();

    /**
     * 按渠道发送结束通知。
     *
     * @param event 执行结束事件
     */
    void notify(ScheduleRunFinished event);
}
