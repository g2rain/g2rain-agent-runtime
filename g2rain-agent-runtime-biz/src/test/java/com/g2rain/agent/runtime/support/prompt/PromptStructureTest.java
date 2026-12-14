package com.g2rain.agent.runtime.support.prompt;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 五组 SYSTEM 提示词中的结构标签开闭成对。
 *
 * @author alpha
 * @since 2026/12/14
 */
class PromptStructureTest {

    private static final List<String> SYSTEMS = List.of(
        IntentPrompt.SYSTEM,
        SkillCandidatePrompt.SYSTEM,
        PlanPrompt.SYSTEM,
        GoalGatePrompt.SYSTEM,
        DialogueSummaryPrompt.SYSTEM,
        ReactPrompt.TEXT
    );

    private static final List<String> TAGS = List.of(
        "input_notes", "rules", "output_format", "examples", "example", "agent_rules", "reply_rules",
        "principles", "finish"
    );

    @Test
    void structuralTagsArePaired() {
        for (String system : SYSTEMS) {
            for (String tag : TAGS) {
                // 只计独立成行的结构标签，正文里的 `<tag>` 引用不算
                int opens = (int) Pattern.compile("(?m)^<" + tag + ">\\s*$").matcher(system).results().count();
                int closes = (int) Pattern.compile("(?m)^</" + tag + ">\\s*$").matcher(system).results().count();
                assertThat(opens).as("%s open/close", tag).isEqualTo(closes);
            }
        }
    }
}
