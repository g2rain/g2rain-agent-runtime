package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;

/**
 * 一次 ReAct 模型调用的 token 预算：窗口扣掉固定部分后，按数据块、节点历史、输出三项分。
 *
 * <pre>{@code
 * avail   = context-window-tokens − fixed
 * output  = max(reserved-output-tokens, avail × output / (data + history + output))
 * rest    = avail − output
 * data    = rest × data / (data + history)
 * history = rest × history / (data + history)
 * }</pre>
 *
 * <p>{@code output} 只用于从窗口中扣出输出空间，不下发。{@code rest ≤ 0} 时数据块和历史预算为 0，输出仍取上面的 output。
 * 比例在启动时校验。</p>
 *
 * @param data    数据块可用的 token
 * @param history 节点历史可用的 token
 * @param output  预留给模型输出的 token
 * @author alpha
 * @since 2026/12/8
 */
public record PromptBudget(int data, int history, int output) {

    /**
     * 按固定部分的 token 数计算三份预算。
     *
     * @param fixedTokens 系统提示、非预算块和工具定义的 token
     * @param capacity    窗口与预留输出
     * @param ratio       三项比例；启动时已校验
     * @return 数据块、历史、输出预算；{@code rest ≤ 0} 时前两项为 0
     */
    public static PromptBudget of(int fixedTokens, RuntimeProperties.Capacity capacity, RuntimeProperties.BudgetRatio ratio) {
        Parts parts = parts(capacity, ratio);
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
     * @param capacity    窗口与预留输出
     * @param ratio       三项比例；启动时已校验
     * @return {@code avail − output}
     */
    public static int rest(int fixedTokens, RuntimeProperties.Capacity capacity, RuntimeProperties.BudgetRatio ratio) {
        Parts parts = parts(capacity, ratio);
        return parts.avail(fixedTokens) - outputOf(parts, fixedTokens);
    }

    /**
     * 读当前窗口和比例。
     *
     * @param capacity 窗口与预留输出
     * @param ratio    三项比例
     * @return 一次计算用到的窗口和比例
     */
    private static Parts parts(RuntimeProperties.Capacity capacity, RuntimeProperties.BudgetRatio ratio) {
        return new Parts(capacity.getContextWindowTokens(), capacity.getReservedOutputTokens(),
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
