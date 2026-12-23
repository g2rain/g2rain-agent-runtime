package com.g2rain.agent.runtime.domain.decision;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Locale;

/**
 * Turn（本轮）意图模式：当前请求如何处理任务。
 *
 * <p>入口决策把自然语言请求收敛为有限分支；每个分支再由编排决定是否继续现有任务、
 * 创建新任务或只生成回复。每个模式持有对应的用户可见文案。是否续跑、新建任务、
 * 带入前情、沿用或新建计划、放弃上一脉络，由本枚举的方法表示。
 * 枚举值不携带任务数据，也不应使用 ordinal 参与持久化。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
public enum TurnMode {

    /**
     * 全新开局（常见于第一次提出可执行目标）。
     * <p>
     * 新建 Task 与计划，不继承上一 Task 留下的任务前情。
     * 例：用户提出与之前无关的全新目标。
     * </p>
     */
    START_FRESH(RuntimeMessage.MODE_START_FRESH),

    /**
     * 继续当前 Task（执行过程中的推进 / 挂起恢复）。
     * <p>
     * 在已有 Task / 计划上继续执行，包括挂起后的恢复。
     * 例：用户确认审批后，接着跑焦点节点。
     * </p>
     */
    CONTINUE_TASK(RuntimeMessage.MODE_CONTINUE_TASK),

    /**
     * 带任务前情开局（上一 Task 结束后，相关新目标再开）。
     * <p>
     * 新建 Task 与计划，但继承上一 Task 留下的任务前情。
     * 不是挂起场景里的追问回复，而是新 Task 复用可过期衔接包。
     * 例：上一单查完订单后，用户接着问退款进度。
     * </p>
     */
    START_WITH_CONTEXT(RuntimeMessage.MODE_START_WITH_CONTEXT),

    /**
     * 替换当前 Task（执行中途改办别的事）。
     * <p>
     * 放弃当前进行中的 Task 脉络，按新目标重新选 Agent、开 Task / 计划。
     * 例：用户明确改口，不再做当前这件事。
     * </p>
     */
    REPLACE_TASK(RuntimeMessage.MODE_REPLACE_TASK),

    /**
     * 切换 Agent（执行中途换人后重开）。
     * <p>
     * 放弃当前 Task 脉络，换 Agent 后重新开 Task / 计划。
     * 与 {@link #REPLACE_TASK} 同属「弃旧开新」，差别在用户是否明确要求换人。
     * </p>
     */
    SWITCH_AGENT(RuntimeMessage.MODE_SWITCH_AGENT),

    /**
     * 取消当前任务后本轮不再开新（结构化 CANCEL 按钮之外，模型也可给出）。
     * <p>
     * 放弃当前 Task 脉络，不新建、不构图。
     * </p>
     */
    CANCEL_TASK(RuntimeMessage.MODE_CANCEL_TASK),

    /**
     * 仅回复（任意处理步骤都可能出现：本轮不推进 Task）。
     * <p>
     * 不续跑、不新建、不构图，只生成回复。
     * 例：闲聊或无需执行技能的简短问答。
     * </p>
     */
    REPLY_ONLY(RuntimeMessage.MODE_REPLY_ONLY),

    /**
     * 待用户确认（意图模型不输出此值）。
     * <p>
     * 存在待确认的写操作、用户只输入了文字而未显式确认时，由调度器产生；
     * 本轮不推进任务，只向用户确认是否继续执行。
     * </p>
     */
    UNCERTAIN(RuntimeMessage.MODE_UNCERTAIN);

    /**
     * 本模式展示给用户的文案。
     */
    private final RuntimeMessage message;

    /**
     * 绑定本模式对应的用户可见文案。
     *
     * @param message 与本模式一一对应的文案
     */
    TurnMode(RuntimeMessage message) {
        this.message = message;
    }

    /**
     * 本模式展示给用户的文案。
     *
     * @return 对应的 {@link RuntimeMessage}
     */
    public RuntimeMessage message() {
        return message;
    }

    /**
     * 判断本轮是否不推进任务图。
     *
     * <p>{@code UNCERTAIN} 和 {@code REPLY_ONLY} 都不会创建、恢复或执行任务；其它模式表示
     * 请求意图是面向任务处理的，后续仍需经过入口校验。</p>
     *
     * @return {@code UNCERTAIN} / {@code REPLY_ONLY} 为 true
     */
    public boolean skipsTask() {
        return this == UNCERTAIN || this == REPLY_ONLY;
    }

    /**
     * 判断该模式是否需要为本轮选择数字员工。
     *
     * @return {@code START_FRESH} / {@code START_WITH_CONTEXT} / {@code REPLACE_TASK} / {@code SWITCH_AGENT} 为 true
     */
    public boolean selectsAgent() {
        return this == START_FRESH || this == START_WITH_CONTEXT || this == REPLACE_TASK || this == SWITCH_AGENT;
    }

    /**
     * 判断本轮是否在已有 Task 上继续跑。
     *
     * @return {@code CONTINUE_TASK} 为 true
     */
    public boolean shouldContinue() {
        return this == CONTINUE_TASK;
    }

    /**
     * 判断本轮是否新建 Task。
     *
     * @return {@code START_FRESH}、{@code START_WITH_CONTEXT}、{@code REPLACE_TASK}、{@code SWITCH_AGENT} 为 true
     */
    public boolean createTask() {
        return this == START_FRESH || this == START_WITH_CONTEXT || this == REPLACE_TASK || this == SWITCH_AGENT;
    }

    /**
     * 判断规划时是否带入最近任务。
     *
     * <p>节点层始终装入任务前情，不受此影响。</p>
     *
     * @return {@code START_WITH_CONTEXT} 为 true
     */
    public boolean useContinuity() {
        return this == START_WITH_CONTEXT;
    }

    /**
     * 判断是否沿用已有执行计划。
     *
     * @return {@code CONTINUE_TASK} 为 true
     */
    public boolean loadExistingPlan() {
        return this == CONTINUE_TASK;
    }

    /**
     * 判断是否重新规划并构图。
     *
     * @return {@code START_FRESH}、{@code START_WITH_CONTEXT}、{@code REPLACE_TASK}、{@code SWITCH_AGENT} 为 true
     */
    public boolean createPlan() {
        return this == START_FRESH || this == START_WITH_CONTEXT || this == REPLACE_TASK || this == SWITCH_AGENT;
    }

    /**
     * 判断是否放弃上一任务脉络。
     *
     * <p>替换当前任务、切换数字员工、取消当前任务时为 true。</p>
     *
     * @return {@code REPLACE_TASK}、{@code SWITCH_AGENT}、{@code CANCEL_TASK} 为 true
     */
    public boolean abandonPrevious() {
        return this == REPLACE_TASK || this == SWITCH_AGENT || this == CANCEL_TASK;
    }

    /**
     * 宽松解析模型输出的模式名：忽略大小写与首尾空白，无法识别时返回 {@code null}。
     * <pre>{@code
     * TurnMode.of(" start_fresh ");  // START_FRESH
     * TurnMode.of("NEW_TASK");       // null
     * }</pre>
     *
     * @param raw 模型输出的模式名；可空
     * @return 对应模式；无法识别为 {@code null}
     */
    @JsonCreator
    public static @Nullable TurnMode of(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }

        String key = raw.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values()).filter(mode -> mode.name().equals(key)).findFirst().orElse(null);
    }
}
