package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.domain.state.task.NodeAction;
import com.g2rain.agent.runtime.domain.tool.Observation;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DefaultReActLoop} 记账：带摘要的观测记摘要，不记结果正文。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DefaultReActLoopRememberTest {

    @Test
    void recap_storesSummaryNotBody() {
        String summary = "已读取 e1 的 整份[0..2)，需要时重新读取";
        Observation observation = Observation.success("{\"items\":[1,2]}", null).withRecap(summary);

        NodeAction action = DefaultReActLoop.remembered(1, "c1", "read", "{}", observation);

        assertThat(action.recap()).isTrue();
        assertThat(action.message()).isEqualTo(summary);
    }

    @Test
    void withoutRecap_storesResult() {
        Observation observation = Observation.success("查到了", null);

        NodeAction action = DefaultReActLoop.remembered(1, "c1", "read", "{}", observation);

        assertThat(action.recap()).isFalse();
        assertThat(action.message()).isEqualTo("查到了");
    }
}
