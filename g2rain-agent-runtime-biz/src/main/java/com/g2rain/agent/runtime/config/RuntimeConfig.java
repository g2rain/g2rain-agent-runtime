package com.g2rain.agent.runtime.config;


import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallbackProvider;
import com.g2rain.agent.runtime.support.tool.BuiltinTools;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.agent.runtime.support.tool.CapabilityRegistry;
import com.g2rain.agent.runtime.support.trace.Trace;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * RuntimeConfig：Runtime 通用 Bean（如内置工具回调提供者），并在启动时绑定链路轨迹配置。
 * <p>
 * Turn（本轮）= 一次用户请求从进入到产出结果的完整处理。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Configuration
public class RuntimeConfig {

    /**
     * 启动时把轨迹配置以对象引用绑定到 {@link Trace}，配置中心刷新后实时生效。
     *
     * @param properties Runtime 配置
     */
    public RuntimeConfig(RuntimeProperties properties) {
        Trace.bind(properties.getTrace());
        RuntimeProperties.State state = properties.getState();
        if (state.getDialogueMax() <= state.getDialogueKeepTurns() * 2) {
            throw new IllegalStateException("dialogueMax 必须大于 dialogueKeepTurns 的两倍");
        }
        RuntimeProperties.BudgetRatio ratio = properties.getReact().getBudgetRatio();
        int data = ratio.getData();
        int history = ratio.getHistory();
        int output = ratio.getOutput();
        long sum = (long) data + history + output;
        if (data < 0 || history < 0 || output < 0 || sum == 0) {
            throw new IllegalStateException("g2rain.agent.runtime.react.budget-ratio 无效：三项之和不能为 0，任一项不能为负");
        }
        double itemMaxRatio = properties.getReact().getItemMaxRatio();
        if (itemMaxRatio <= 0 || itemMaxRatio > 1) {
            throw new IllegalStateException("g2rain.agent.runtime.react.item-max-ratio 无效：须大于 0 且不超过 1");
        }
        double historyTargetRatio = properties.getReact().getHistoryTargetRatio();
        if (historyTargetRatio <= 0 || historyTargetRatio > 1) {
            throw new IllegalStateException("g2rain.agent.runtime.react.history-target-ratio 无效：须大于 0 且不超过 1");
        }
        double evidenceMaxRatio = properties.getGoalGate().getEvidenceMaxRatio();
        if (evidenceMaxRatio <= 0 || evidenceMaxRatio > 1) {
            throw new IllegalStateException("g2rain.agent.runtime.goal-gate.evidence-max-ratio 无效：须大于 0 且不超过 1");
        }
    }

    /**
     * 把全部 BuiltinTools 收成 Spring AI ToolCallback 提供者。
     *
     * @param tools 内置工具实现列表
     * @return 回调提供者
     */
    @Bean
    BuiltinToolCallbackProvider builtinToolCallbackProvider(List<BuiltinTools> tools) {
        // 扫描全部 BuiltinTools Bean，装饰为带 category/action 的 ToolCallback
        return new BuiltinToolCallbackProvider(tools);
    }

    /**
     * 能力说明目录：供证据投影与提示词组装按工具名查说明。
     *
     * @param capabilities 能力实现
     * @return 能力说明目录
     */
    @Bean
    CapabilityCatalog capabilityCatalog(List<Capability> capabilities) {
        return new CapabilityCatalog(capabilities);
    }

    /**
     * 收集能力工具 Bean 并校验名称；可为空列表。
     *
     * @param capabilities   能力实现
     * @param builtinTools   内置工具（用于同名冲突）
     * @param evidenceReader 证据读取器
     * @param stateFacade    状态门面
     * @return 能力注册表
     */
    @Bean
    CapabilityRegistry capabilityRegistry(List<Capability> capabilities, BuiltinToolCallbackProvider builtinTools,
                                          EvidenceReader evidenceReader, RuntimeStateFacade stateFacade) {
        return new CapabilityRegistry(capabilities, builtinTools, evidenceReader, stateFacade);
    }
}
