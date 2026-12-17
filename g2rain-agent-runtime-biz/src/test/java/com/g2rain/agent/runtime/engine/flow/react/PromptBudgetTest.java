package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeConfig;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link PromptBudget}：缺省比例、预留输出盖过比例份额、固定部分超窗口。
 *
 * @author alpha
 * @since 2026/12/8
 */
class PromptBudgetTest {

    /** 窗口 32000、预留 4000、比例 3:5:2、固定部分为 0。 */
    @Test
    void defaults() {
        PromptBudget budget = budget(windowed(new RuntimeProperties()), 0);

        assertThat(budget.output()).isEqualTo(6400);
        assertThat(budget.data()).isEqualTo(9600);
        assertThat(budget.history()).isEqualTo(16000);
    }

    /** 预留输出大于按比例分到的份额时，以预留为准。 */
    @Test
    void reservedOutput_winsOverShare() {
        RuntimeProperties properties = windowed(new RuntimeProperties());
        properties.getCapacity().setReservedOutputTokens(10000);
        PromptBudget budget = budget(properties, 0);

        assertThat(budget.output()).isEqualTo(10000);
        assertThat(budget.data()).isEqualTo(8250);
        assertThat(budget.history()).isEqualTo(13750);
    }

    /** 固定部分已经超过窗口：rest ≤ 0，数据块和历史没有可分的份额。 */
    @Test
    void fixedExceedsWindow_restNotPositive() {
        RuntimeProperties properties = windowed(new RuntimeProperties());

        PromptBudget budget = budget(properties, 40000);

        assertThat(rest(properties, 40000)).isLessThanOrEqualTo(0);
        assertThat(budget.data()).isZero();
        assertThat(budget.history()).isZero();
        assertThat(budget.output()).isEqualTo(4000);
    }

    /** 比例出现负数时启动失败，服务起不来。 */
    @Test
    void negativeRatio_fails() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getReact().getBudgetRatio().setData(-1);

        assertThatThrownBy(() -> new RuntimeConfig(properties)).isInstanceOf(IllegalStateException.class);
    }

    private static RuntimeProperties windowed(RuntimeProperties properties) {
        // 本用例按 32K 窗口写死期望值；缺省容量已改为 64K
        properties.getCapacity().setContextWindowTokens(32000);
        return properties;
    }

    private static PromptBudget budget(RuntimeProperties properties, int fixedTokens) {
        return PromptBudget.of(fixedTokens, properties.getCapacity(), properties.getReact().getBudgetRatio());
    }

    private static int rest(RuntimeProperties properties, int fixedTokens) {
        return PromptBudget.rest(fixedTokens, properties.getCapacity(), properties.getReact().getBudgetRatio());
    }
}
