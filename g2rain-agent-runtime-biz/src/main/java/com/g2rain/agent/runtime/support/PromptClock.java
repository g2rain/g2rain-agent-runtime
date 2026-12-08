package com.g2rain.agent.runtime.support;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 提示词中的当前日期：模型理解与计算日期、时间时以此为准。
 *
 * <p>只精确到日，避免每次请求的提示词都不同而失去前缀缓存。时区取 JVM 默认时区（部署时由 {@code TZ} 设定），
 * 与各服务生成、格式化业务时间所用的时区一致。</p>
 *
 * @author alpha
 * @since 2026/12/1
 */
@Component
public class PromptClock {

    /**
     * 当前日期与时区，如 {@code 2026-12-01 Asia/Shanghai}。
     *
     * @return 写入提示词的日期文本
     */
    public String today() {
        ZoneId zone = zone();
        return LocalDate.now(zone) + " " + zone.getId();
    }

    /**
     * 提示词与历史时间共用的时区。
     *
     * @return 当前默认时区
     */
    public ZoneId zone() {
        return ZoneId.systemDefault();
    }
}
