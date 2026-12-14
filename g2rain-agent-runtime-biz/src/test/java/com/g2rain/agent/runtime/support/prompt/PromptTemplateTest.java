package com.g2rain.agent.runtime.support.prompt;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能筛选、任务规划、答复整理三份提示词模板：只有一个数据占位符，填入后数据位于 input 标签内，并以输出指令结尾。
 *
 * @author alpha
 * @since 2026/10/11
 */
class PromptTemplateTest {

    private static final List<String> TEMPLATES = List.of(
        SkillCandidatePrompt.USER, PlanPrompt.USER, GoalGatePrompt.USER
    );

    @Test
    void eachTemplateHasExactlyOnePlaceholder() {
        TEMPLATES.forEach(template -> assertThat(template.split("%s", -1)).hasSize(2));
    }

    @Test
    void dataComesBeforeOutputInstruction() {
        String data = "{\"input\":\"查一下网站\"}";
        TEMPLATES.forEach(template -> {
            String user = template.formatted(data);
            int open = user.indexOf("<input>");
            int close = user.indexOf("</input>");
            assertThat(open).isGreaterThanOrEqualTo(0);
            assertThat(close).isGreaterThan(open);
            assertThat(user.substring(open, close + "</input>".length())).contains(data);
            assertThat(user.strip()).endsWith("输出 JSON。");
        });
    }
}
