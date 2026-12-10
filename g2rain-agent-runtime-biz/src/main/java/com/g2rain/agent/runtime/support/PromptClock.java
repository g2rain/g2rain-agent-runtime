package com.g2rain.agent.runtime.support;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 提示词中的当前日期：模型理解与计算日期、时间时以此为准。
 *
 * <p>只精确到日，避免每次请求的提示词都不同而失去前缀缓存。时区由调用方传入（本轮 {@code turn.zone()}）。</p>
 *
 * @author alpha
 * @since 2026/12/1
 */
@Component
public class PromptClock {

    /**
     * 按给定时区取当前日期，如 {@code 2026-12-10 Asia/Shanghai}。
     *
     * @param zone 时区
     * @return 写入提示词的日期文本
     */
    public String today(ZoneId zone) {
        return LocalDate.now(zone) + " " + zone.getId();
    }

    /**
     * 返回调用方给出的时区，供历史时间边界换算。
     *
     * @param zone 时区
     * @return 同一时区
     */
    public ZoneId zone(ZoneId zone) {
        return zone;
    }
}
