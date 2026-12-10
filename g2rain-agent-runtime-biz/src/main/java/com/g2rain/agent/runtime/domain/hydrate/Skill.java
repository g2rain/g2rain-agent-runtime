package com.g2rain.agent.runtime.domain.hydrate;


import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Skill（技能）：本轮装载后的一条可执行能力单元。
 * <p>
 * 用唯一键标识，可带语义短描述（给筛选/规划看）、操作手册（给执行看），以及技能契约。
 * 业务工具名由契约 {@code tools} 键派生，见 {@link #toolNames()}。
 * </p>
 *
 * @param skillKey     技能唯一键
 * @param skillName    技能名称（给人看的标题）；可空
 * @param semanticDesc 语义短描述；可空（候选筛选 / 规划目录用）
 * @param skillManual  技能操作说明/手册文本；可空（执行/ReAct 用）
 * @param contract     技能契约；可空
 * @param pin          动作语义版本标记；契约模式或未声明 source 时为 {@code null}
 * @author alpha
 * @since 2026/8/21
 */
public record Skill(String skillKey, @Nullable String skillName, @Nullable String semanticDesc,
                    @Nullable String skillManual, @Nullable SkillContract contract, @Nullable String pin) {

    /**
     * 仅带技能键的轻量构造：无短描述、无手册、无契约、无版本标记。
     *
     * @param skillKey 技能唯一键
     */
    public Skill(String skillKey) {
        this(skillKey, null, null, null, null, null);
    }

    /**
     * 带手册与契约、暂无短描述的构造。
     *
     * @param skillKey    技能唯一键
     * @param skillManual 操作手册；可空
     * @param contract    契约；可空
     */
    public Skill(String skillKey, @Nullable String skillManual, @Nullable SkillContract contract) {
        this(skillKey, null, null, skillManual, contract, null);
    }

    /**
     * 该技能可调用的业务工具名：取自契约 {@code tools} 的键；无契约或无工具为空列表。
     *
     * @return 业务工具注册名；空表示无业务工具
     */
    public List<String> toolNames() {
        if (Objects.isNull(contract) || contract.getTools().isEmpty()) {
            return List.of();
        }
        return List.copyOf(contract.getTools().keySet());
    }

    /**
     * 给人看的标题：有技能名称用名称，否则退回技能键。
     *
     * <p>例：{@code cms.structure.manage} 的标题为"站点与信息架构管理"。</p>
     *
     * @return 标题
     */
    public String title() {
        return Strings.isNotBlank(skillName) ? skillName.trim() : skillKey;
    }

    /**
     * 可作为节点完成目标的写工具：直接取契约声明的写操作（工具清单已由 Studio 从契约键产出）。
     *
     * @return 写工具注册名；没有为空列表
     */
    public List<String> writeTools() {
        if (Objects.isNull(contract)) {
            return List.of();
        }

        return contract.writeTools();
    }

    /**
     * 技能默认完成目标：契约 target，且须是 {@link #writeTools()} 之一。
     *
     * @return 写工具注册名；未配置或不可用为 {@code null}
     */
    public @Nullable String target() {
        String target = Objects.isNull(contract) ? null : Strings.blankToNull(contract.getTarget());
        return Objects.nonNull(target) && writeTools().contains(target) ? target : null;
    }
}
