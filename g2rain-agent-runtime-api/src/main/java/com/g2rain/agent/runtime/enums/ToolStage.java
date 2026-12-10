package com.g2rain.agent.runtime.enums;


/**
 * 工具调用拦截环节，按执行顺序排列。
 *
 * <p>拦截器按本枚举的序号排序；拦截记录的 {@code blockedBy} 写本枚举名。</p>
 *
 * @author alpha
 * @since 2026/12/10
 */
public enum ToolStage {

    /**
     * 写范围：计划分给其他节点的写操作，本节点不得抢先执行。
     */
    WRITE_SCOPE,

    /**
     * 入参策略：收窄 schema、校验必填后写回参数。
     */
    ARG_POLICY,

    /**
     * 入参绑定：按契约来源与常量填写入参并记来源。
     */
    ARG_BINDING,

    /**
     * 参数契约：校验溯源，缺失或来源不可信时拒调。
     */
    PARAM_CONTRACT,

    /**
     * 附加检查：依次调用全部调用前检查，首个拒绝即短路。
     */
    GUARD,

    /**
     * 指纹：同一工具同入参连续成功时预警或熔断。
     */
    FINGERPRINT,

    /**
     * 写闸：写工具的确认与预写登记。
     */
    WRITE_GATE,

    /**
     * 证据：真实调用后把观测结算或登记为证据。
     */
    EVIDENCE,

    /**
     * 响应契约：调用后嗅探业务成败，失败则改写观测。
     */
    RESPONSE_CONTRACT
}
