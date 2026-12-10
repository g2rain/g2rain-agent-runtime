package com.g2rain.agent.runtime.engine.flow.react;


import com.g2rain.model.nexus.dto.ChatCompletionRequest;

/**
 * PromptAssembler（提示组装）：把本轮交互历史、可见工具表与节点现场拼成一次模型请求。
 *
 * <p>只负责组请求，不调用模型、不改写任务记忆。同一轮先 {@link #prepare}，再按预算组装，避免投影算三遍。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
public interface PromptAssembler {

    /**
     * 本轮准备结果：预算、是否占满窗口与组装共用同一份投影。
     */
    interface Round {

        /**
         * 三份 token 预算。
         *
         * @return 数据块 / 历史 / 输出预算
         */
        PromptBudget budget();

        /**
         * 固定部分是否已经占满窗口（{@code rest ≤ 0}）。
         *
         * @return 占满时为 {@code true}
         */
        boolean exhausted();

        /**
         * 按本轮数据块预算组装。
         *
         * @return 发给模型网关的请求
         */
        ChatCompletionRequest assemble();

        /**
         * 用指定的数据块预算组装。超窗口重试时数据预算减半。
         *
         * @param dataBudget 数据块 token 预算
         * @return 发给模型网关的请求
         */
        ChatCompletionRequest assemble(int dataBudget);
    }

    /**
     * 投影与计预算一次，供本轮 measure / exhausted / assemble 复用。
     *
     * @param request 组装入参
     * @return 本轮准备结果
     */
    Round prepare(PromptAssembleRequest request);

    /**
     * 组装聊天补全请求。
     *
     * @param request 组装入参
     * @return 发给模型网关的请求
     */
    ChatCompletionRequest assemble(PromptAssembleRequest request);

    /**
     * 用指定的数据块预算组装。超窗口重试时数据预算减半。输出只在预算里占位，不下发。
     *
     * @param request    组装入参
     * @param dataBudget 数据块 token 预算
     * @return 发给模型网关的请求
     */
    ChatCompletionRequest assemble(PromptAssembleRequest request, int dataBudget);

    /**
     * 按当前固定部分计算预算。历史不计入固定部分。
     *
     * @param request 组装入参
     * @return 三份预算
     */
    PromptBudget measure(PromptAssembleRequest request);

    /**
     * 固定部分是否已经占满窗口（{@code rest ≤ 0}）。
     *
     * @param request 组装入参
     * @return 占满时为 {@code true}
     */
    boolean exhausted(PromptAssembleRequest request);
}
