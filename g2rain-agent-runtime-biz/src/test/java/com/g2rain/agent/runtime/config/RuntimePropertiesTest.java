package com.g2rain.agent.runtime.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RuntimeProperties} 的缺省值。
 *
 * @author alpha
 * @since 2026/12/8
 */
class RuntimePropertiesTest {

    @Test
    void capacityDefaults() {
        RuntimeProperties.Capacity capacity = new RuntimeProperties().getCapacity();

        assertThat(capacity.getContextWindowTokens()).isEqualTo(32000);
        assertThat(capacity.getReservedOutputTokens()).isEqualTo(4000);
        assertThat(capacity.getEstimateMargin()).isEqualTo(0.1d);
    }
}
