package com.g2rain.agent.runtime.engine.tools;


import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.enums.ToolStage;
import org.springframework.core.Ordered;

import java.util.Optional;

/**
 * 工具调用拦截器。
 *
 * <p>{@link #before(ToolInvokeRequest)} 用于调用前校验、参数改写和短路；
 * {@link #after(ToolInvokeRequest, Observation)} 用于处理工具结果。执行顺序由
 * {@link #stage()} 的声明序决定，{@link #getOrder()} 默认返回其序号；after 通常按调用前顺序的逆序执行。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
public interface ToolInterceptor extends Ordered {

    /**
     * 本拦截器所在的拦截环节；声明顺序即执行顺序。
     *
     * @return 拦截环节
     */
    ToolStage stage();

    /**
     * 拦截链顺序，数值小的先执行。
     *
     * @return {@link #stage()} 的序号
     */
    @Override
    default int getOrder() {
        return stage().ordinal();
    }

    /**
     * 在实际工具调用前执行检查或参数准备。
     *
     * @param request 本次调用请求
     * @return 阻断观测；返回 {@link Optional#empty()} 表示允许继续调用
     */
    default Optional<Observation> before(ToolInvokeRequest request) {
        return Optional.empty();
    }

    /**
     * 在工具调用或前置短路完成后处理观测结果。
     *
     * @param request 本次调用请求
     * @param result  真实调用或前置短路后的观测
     * @return 传递给下一个拦截器或调用方的观测
     */
    default Observation after(ToolInvokeRequest request, Observation result) {
        return result;
    }
}
