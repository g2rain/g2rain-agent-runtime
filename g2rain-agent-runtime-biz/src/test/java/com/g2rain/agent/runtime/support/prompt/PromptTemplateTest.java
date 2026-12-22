package com.g2rain.agent.runtime.support.prompt;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能筛选、任务规划、答复整理三份提示词模板：数据位于 input 标签内，并以输出指令结尾；后两份另带当前时间。
 *
 * @author alpha
 * @since 2026/10/11
 */
class PromptTemplateTest {

    @Test
    void placeholdersMatchArguments() {
        assertThat(SkillCandidatePrompt.USER.split("%s", -1)).hasSize(2);
        assertThat(PlanPrompt.USER.split("%s", -1)).hasSize(3);
        assertThat(GoalGatePrompt.USER.split("%s", -1)).hasSize(3);
    }

    @Test
    void dataComesBeforeOutputInstruction() {
        String data = "{\"input\":\"查一下网站\"}";
        String now = "2026-12-01 09:30:05 Asia/Shanghai";
        List<String> prompts = List.of(SkillCandidatePrompt.USER.formatted(data),
            PlanPrompt.USER.formatted(now, data), GoalGatePrompt.USER.formatted(now, data));
        prompts.forEach(user -> {
            int open = user.indexOf("<input>");
            int close = user.indexOf("</input>");
            assertThat(open).isGreaterThanOrEqualTo(0);
            assertThat(close).isGreaterThan(open);
            assertThat(user.substring(open, close + "</input>".length())).contains(data);
            assertThat(user.strip()).endsWith("输出 JSON。");
        });
    }
}
