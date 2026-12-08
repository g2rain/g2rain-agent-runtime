package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import org.springframework.stereotype.Component;

/**
 * 按上下文窗口和比例算出数据块、节点历史、输出三份 token 预算。
 *
 * <pre>{@code
 * avail   = context-window-tokens − fixed
 * output  = max(reserved-output-tokens, avail × output / (data + history + output))
 * rest    = avail − output
 * data    = rest × data / (data + history)
 * history = rest × history / (data + history)
 * }</pre>
 *
 * <p>{@code rest ≤ 0} 时数据块和历史预算为 0，输出仍取上面的 output。比例三项之和为 0 或任一项为负时，
 * 构造即失败，服务起不来。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
@Component
public class PromptBudgeter {

    /**
     * 窗口、预留输出和比例。固定部分的 token 由调用方算好再传进来。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * @param runtimeProperties 运行配置
     */
    public PromptBudgeter(RuntimeProperties runtimeProperties) {
        this.runtimeProperties = runtimeProperties;
        // 比例非法时直接失败，避免带着 0 或负数把预算算歪
        validate(runtimeProperties.getReact().getBudgetRatio());
    }

    /**
     * 按固定部分的 token 数计算三份预算。
     *
     * @param fixedTokens 系统提示、非预算块和工具定义的 token
     * @return 数据块、历史、输出预算；{@code rest ≤ 0} 时前两项为 0
     */
    public PromptBudget budget(int fixedTokens) {
        Parts parts = parts();
        int output = outputOf(parts, fixedTokens);
        int rest = parts.avail(fixedTokens) - output;
        // 固定部分已经吃满，或历史和数据的比例都是 0：这两项没有可分的份额
        if (rest <= 0 || parts.variable() == 0) {
            return new PromptBudget(0, 0, output);
        }
        int data = (int) ((long) rest * parts.data / parts.variable());
        int history = (int) ((long) rest * parts.history / parts.variable());
        return new PromptBudget(data, history, output);
    }

    /**
     * 固定部分扣掉输出预算后剩下的 token。小于等于 0 表示窗口已经被固定部分占满。
     *
     * @param fixedTokens 系统提示、非预算块和工具定义的 token
     * @return {@code avail − output}
     */
    public int rest(int fixedTokens) {
        Parts parts = parts();
        return parts.avail(fixedTokens) - outputOf(parts, fixedTokens);
    }

    /**
     * 读当前比例。调用时再读，配置刷新后下一次计算就用新值。
     *
     * @return 窗口、预留输出和三项比例
     */
    private Parts parts() {
        RuntimeProperties.React react = runtimeProperties.getReact();
        RuntimeProperties.BudgetRatio ratio = react.getBudgetRatio();
        validate(ratio);
        return new Parts(runtimeProperties.getCapacity().getContextWindowTokens(),
            runtimeProperties.getCapacity().getReservedOutputTokens(),
            ratio.getData(), ratio.getHistory(), ratio.getOutput());
    }

    /**
     * 输出预算：预留输出和按比例分到的份额里取较大的，且不小于 0。
     *
     * @param parts       当前窗口和比例
     * @param fixedTokens 固定部分 token
     * @return 输出预算
     */
    private static int outputOf(Parts parts, int fixedTokens) {
        int share = (int) ((long) parts.avail(fixedTokens) * parts.output / parts.sum());
        return Math.max(0, Math.max(parts.reserved, share));
    }

    /**
     * 比例三项之和为 0，或任一项为负，都不能用来分预算。
     *
     * @param ratio 比例配置
     */
    private static void validate(RuntimeProperties.BudgetRatio ratio) {
        int data = ratio.getData();
        int history = ratio.getHistory();
        int output = ratio.getOutput();
        long sum = (long) data + history + output;
        if (data < 0 || history < 0 || output < 0 || sum == 0) {
            throw new IllegalStateException("g2rain.agent.runtime.react.budget-ratio 无效：三项之和不能为 0，任一项不能为负");
        }
    }

    /**
     * 一次计算用到的窗口和比例，避免中途配置被改掉导致前后不一致。
     *
     * @param window   上下文窗口
     * @param reserved 预留输出
     * @param data     数据块比例
     * @param history  历史比例
     * @param output   输出比例
     */
    private record Parts(int window, int reserved, int data, int history, int output) {

        /**
         * 窗口减去固定部分。
         *
         * @param fixedTokens 固定部分 token
         * @return 还可分配的 token，可以是负数
         */
        int avail(int fixedTokens) {
            return window - fixedTokens;
        }

        /**
         * 三项比例之和。
         *
         * @return 比例总和，校验后大于 0
         */
        int sum() {
            return data + history + output;
        }

        /**
         * 数据块和历史的比例之和，用来在 rest 里再分这两项。
         *
         * @return 可变部分的比例和
         */
        int variable() {
            return data + history;
        }
    }
}
