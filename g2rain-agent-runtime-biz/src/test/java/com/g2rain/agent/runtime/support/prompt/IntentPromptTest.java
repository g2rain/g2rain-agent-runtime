package com.g2rain.agent.runtime.support.prompt;

import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.decision.TurnScene;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 意图提示词模板：占位符、结尾输出指令与场景规则覆盖。
 *
 * @author alpha
 * @since 2026/10/10
 */
class IntentPromptTest {

    @Test
    void userTemplateHasExactlyFourPlaceholders() {
        assertThat(IntentPrompt.USER.split("%s", -1)).hasSize(5);
    }

    @Test
    void userPromptEndsWithOutputInstruction() {
        String user = IntentPrompt.USER.formatted(TurnScene.FRESH.name(), "{\"agentLocked\":false}",
            "2026-12-01 09:30:05 Asia/Shanghai", "帮我开张发票");

        assertThat(user).contains("<scene>FRESH</scene>", "<now>2026-12-01 09:30:05 Asia/Shanghai</now>", "<user_input>帮我开张发票</user_input>");
        assertThat(user.strip()).endsWith("输出 JSON。");
    }

    @Test
    void everySceneModeIsDescribed() {
        for (TurnScene scene : TurnScene.values()) {
            assertThat(IntentPrompt.SYSTEM).contains(scene.name() + "（");
            for (TurnMode mode : scene.modes(false)) {
                assertThat(IntentPrompt.SYSTEM).contains("→ `" + mode.name() + "`");
            }
        }
        assertThat(IntentPrompt.SYSTEM).doesNotContain(TurnMode.UNCERTAIN.name());
    }

    /** 上下文说明与选人规则都覆盖通用能力。 */
    @Test
    void capabilitiesTakePartInAgentSelection() {
        String system = IntentPrompt.SYSTEM;
        assertThat(system.substring(system.indexOf("<input_notes>"), system.indexOf("</input_notes>")))
            .contains("`capabilities`");
        assertThat(system.substring(system.indexOf("<agent_rules>"), system.indexOf("</agent_rules>")))
            .contains("`capabilities`");
    }

    /** WRITE_PENDING 下“要求修改”在“同意执行”之前，且为 REPLY_ONLY；reply_rules 有修改说明。 */
    @Test
    void writePending_modifyBeforeContinue_replyOnly() {
        String system = IntentPrompt.SYSTEM;
        int writePending = system.indexOf("WRITE_PENDING（");
        int modify = system.indexOf("要求修改待确认操作的内容", writePending);
        int continueTask = system.indexOf("同意执行", writePending);
        assertThat(modify).isGreaterThan(writePending);
        assertThat(continueTask).isGreaterThan(modify);
        int replyRules = system.indexOf("<reply_rules>");
        int replyRulesEnd = system.indexOf("</reply_rules>");
        assertThat(system.substring(replyRules, replyRulesEnd)).contains("说明待确认的操作不能直接修改");
    }
}
