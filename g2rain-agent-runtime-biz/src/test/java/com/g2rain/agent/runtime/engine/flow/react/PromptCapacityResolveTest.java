package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.model.nexus.vo.ModelCapabilityVo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("模型容量合并进预算")
class PromptCapacityResolveTest {

    @Test
    @DisplayName("取到容量时用模型窗口；预留输出取较小值")
    void usesModelWindowAndMinReserved() {
        RuntimeProperties.Capacity fallback = new RuntimeProperties().getCapacity();
        ModelCapabilityVo capability = new ModelCapabilityVo();
        capability.setContextWindow(16000);
        capability.setMaxTokens(1000);

        RuntimeProperties.Capacity resolved = DefaultPromptAssembler.resolveCapacity(fallback, capability);

        assertThat(resolved.getContextWindowTokens()).isEqualTo(16000);
        assertThat(resolved.getReservedOutputTokens()).isEqualTo(1000);
        PromptBudget budget = PromptBudget.of(0, resolved, new RuntimeProperties().getReact().getBudgetRatio());
        assertThat(budget.output()).isGreaterThanOrEqualTo(1000);
    }

    @Test
    @DisplayName("字段为空或取不到时回落配置")
    void fallsBackWhenMissing() {
        RuntimeProperties.Capacity fallback = new RuntimeProperties().getCapacity();
        assertThat(DefaultPromptAssembler.resolveCapacity(fallback, null)).isSameAs(fallback);

        ModelCapabilityVo empty = new ModelCapabilityVo();
        RuntimeProperties.Capacity resolved = DefaultPromptAssembler.resolveCapacity(fallback, empty);
        assertThat(resolved.getContextWindowTokens()).isEqualTo(fallback.getContextWindowTokens());
        assertThat(resolved.getReservedOutputTokens()).isEqualTo(fallback.getReservedOutputTokens());
    }

    @Test
    @DisplayName("模型 maxTokens 大于配置预留时仍用配置预留")
    void reservedUsesConfiguredWhenSmaller() {
        RuntimeProperties.Capacity fallback = new RuntimeProperties().getCapacity();
        ModelCapabilityVo capability = new ModelCapabilityVo();
        capability.setMaxTokens(8000);

        RuntimeProperties.Capacity resolved = DefaultPromptAssembler.resolveCapacity(fallback, capability);
        assertThat(resolved.getReservedOutputTokens()).isEqualTo(4000);
    }
}
