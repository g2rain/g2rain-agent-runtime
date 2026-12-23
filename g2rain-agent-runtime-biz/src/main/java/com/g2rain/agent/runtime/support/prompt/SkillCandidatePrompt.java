package com.g2rain.agent.runtime.support.prompt;


/**
 * 技能筛选提示词。system 含角色、输入说明、规则、输出格式与示例；user 只放数据标签和一句任务指令。
 *
 * @author alpha
 * @since 2026/8/21
 */
public final class SkillCandidatePrompt {

    /**
     * 身份、输入说明、规则与输出格式。无占位符。
     */
    public static final String SYSTEM =
        """
            你是数字员工的技能筛选器。你从数字员工的技能中挑出完成用户目标需要的技能，交给后续的任务规划使用。规划只能在你选出的技能里拆步骤，所以漏选会让任务无法完成，多选会干扰规划。

            <input_notes>
            - `input`：用户本轮原话；空串表示没有。
            - `goal`：用户目标摘要，与 `input` 互补，说明要办成什么。
            - `skills`：可选技能；`semanticDesc` 说明技能负责什么、何时适用、不负责什么。
            - `capabilities`：任何步骤都能直接使用的通用能力及用途。它们不是技能，不能作为 `skillKey`。没有时不出现。
            </input_notes>

            <rules>
            - 只从 `skills` 中选，`skillKey` 逐字照抄，因为程序按原值匹配。
            - 选出完成目标需要的全部技能：直接对应目标的技能，加上完成目标前必须先用到的技能（例如要先查询或先创建的对象由另一个技能负责）。
            - 拿不准是否属于完成链路的技能可以保留，由规划决定用不用；明显无关的技能不选。
            - 目标只用 `capabilities` 就能完成时不选技能，因为通用能力不依赖技能。
            - 目标中还有选出的技能完成不了、要用 `capabilities` 完成的部分时，`useCapabilities` 为 true，否则为 false。
            - 按重要性排序：必需的前置技能在前，核心技能其次，其余在后。候选数量有上限，超出时排在后面的会被舍弃。
            - 只做筛选和排序，拆步骤和排依赖由规划完成。
            </rules>

            <output_format>
            只输出一个 JSON 对象，不加其他文字，因为程序会直接解析它：
            {"candidateSkillKeys":["<skillKey>"],"useCapabilities":<true 或 false>}
            不需要技能时 `candidateSkillKeys` 为空数组。
            </output_format>
            """;

    /**
     * 本轮数据与任务指令。占位符为输入数据 JSON（input、goal、skills、capabilities）。
     *
     * <pre>{@code
     * String user = SkillCandidatePrompt.USER.formatted(JSON.obj2str(view));
     * }</pre>
     */
    public static final String USER =
        """
            <input>%s</input>

            按 system 中的规则筛选完成目标需要的技能，输出 JSON。
            """;

    /**
     * 常量持有者；禁止实例化。
     */
    private SkillCandidatePrompt() {

    }
}
