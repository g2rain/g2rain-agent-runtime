package com.g2rain.agent.runtime.support;

import com.g2rain.agent.runtime.support.prompt.PlanPrompt;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PromptClock}：按 JVM 默认时区给出当前日期，并写入提示词。
 *
 * @author alpha
 * @since 2026/12/1
 */
class PromptClockTest {

    @Test
    void today_usesSystemZone() {
        ZoneId zone = ZoneId.systemDefault();

        assertThat(new PromptClock().today(zone)).isEqualTo(LocalDate.now(zone) + " " + zone.getId());
    }

    @Test
    void now_precisesToSecond() {
        assertThat(new PromptClock().now(ZoneId.of("Asia/Shanghai")))
            .matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} Asia/Shanghai");
    }

    @Test
    void prompts_takeDate() {
        String today = "2026-12-01 Asia/Shanghai";

        assertThat(PlanPrompt.SYSTEM.formatted(today)).contains("当前日期为 " + today);
        assertThat(ReactPrompt.TEXT.formatted("en-US", today, 20))
            .contains("语言标签 en-US").contains("当前日期为 " + today).contains("不超过 20 条");
    }
}
