package com.g2rain.agent.runtime.engine.flow.react;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link StallTracker} 连续无进展计数与上限判定。
 *
 * @author alpha
 * @since 2026/12/10
 */
class StallTrackerTest {

    /**
     * 有进展清零；无进展累加并记住工具与错误码；达上限后 exceeded 为真。
     */
    @Test
    void progressClears_andStallExceedsLimit() {
        StallTracker stall = new StallTracker();

        stall.recordStall("save", "E_WRITE");
        assertThat(stall.lastTool()).isEqualTo("save");
        assertThat(stall.lastErrorCode()).isEqualTo("E_WRITE");
        assertThat(stall.exceeded(2)).isFalse();

        stall.recordProgress();
        assertThat(stall.lastTool()).isNull();
        assertThat(stall.lastErrorCode()).isNull();
        assertThat(stall.exceeded(1)).isFalse();

        stall.recordStall();
        stall.recordStall("delete", "E_DENY");
        assertThat(stall.exceeded(2)).isTrue();
        assertThat(stall.lastTool()).isEqualTo("delete");
        assertThat(stall.lastErrorCode()).isEqualTo("E_DENY");
    }
}
