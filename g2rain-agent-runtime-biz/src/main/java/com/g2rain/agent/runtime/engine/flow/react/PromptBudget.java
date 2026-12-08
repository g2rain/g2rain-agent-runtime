package com.g2rain.agent.runtime.engine.flow.react;

/**
 * 一次 ReAct 模型调用的 token 预算：窗口扣掉固定部分后，按数据块、节点历史、输出三项分。
 *
 * <p>{@code output} 只用于从窗口中扣出输出空间，不下发。</p>
 *
 * @param data    数据块可用的 token
 * @param history 节点历史可用的 token
 * @param output  预留给模型输出的 token
 * @author alpha
 * @since 2026/12/8
 */
public record PromptBudget(int data, int history, int output) {

}
