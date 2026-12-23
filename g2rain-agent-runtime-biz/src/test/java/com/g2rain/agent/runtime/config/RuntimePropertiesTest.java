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

        assertThat(capacity.getContextWindowTokens()).isEqualTo(128000);
        assertThat(capacity.getReservedOutputTokens()).isEqualTo(4000);
        assertThat(capacity.getEstimateMargin()).isEqualTo(0.1d);
        assertThat(new RuntimeProperties().getModel().getTemperature()).isEqualTo(0d);
        assertThat(new RuntimeProperties().getModel().getOverflowRetries()).isEqualTo(1);
    }

    @Test
    void streamAndChatDefaults() {
        RuntimeProperties properties = new RuntimeProperties();

        assertThat(properties.getStream().getMaxLen()).isEqualTo(2000);
        assertThat(properties.getStream().getRetention()).hasMinutes(10);
        assertThat(properties.getStream().getMaxLifetime()).hasHours(2);
        assertThat(properties.getStream().getPollInterval()).hasMillis(500);
        assertThat(properties.getChat().getConversationPageSize()).isEqualTo(20);
        assertThat(properties.getChat().getMessagePageSize()).isEqualTo(30);
        assertThat(properties.getChat().getMaxPageSize()).isEqualTo(100);
    }
}
