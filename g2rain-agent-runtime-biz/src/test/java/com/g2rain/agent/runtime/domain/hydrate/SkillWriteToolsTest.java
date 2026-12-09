package com.g2rain.agent.runtime.domain.hydrate;

import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.spec.ToolSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link Skill#writeTools()}：直接取契约写工具，不与 toolNames 取交集。
 */
class SkillWriteToolsTest {

    @Test
    void writeTools_takesContractWriteToolsWithoutIntersectingToolNames() {
        ToolSpec write = new ToolSpec();
        write.setSideEffect(SideEffect.WRITE);
        ToolSpec read = new ToolSpec();
        read.setSideEffect(SideEffect.NONE);
        SkillContract contract = new SkillContract();
        contract.setTools(Map.of("save", write, "list", read));

        Skill skill = new Skill("cms.article", "cms.article", List.of("list"), null, null, contract, null);

        assertThat(skill.writeTools()).containsExactly("save");
    }
}
