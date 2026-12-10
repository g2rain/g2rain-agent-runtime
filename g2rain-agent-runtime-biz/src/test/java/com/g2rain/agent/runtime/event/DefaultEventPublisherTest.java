package com.g2rain.agent.runtime.event;

import com.g2rain.agent.runtime.domain.state.TurnStatus;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DefaultEventPublisher} 扇出到全部接收端。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultEventPublisherTest {

    @Test
    void publish_deliversToEverySink() {
        List<TurnEvent> first = new ArrayList<>();
        List<TurnEvent> second = new ArrayList<>();
        DefaultEventPublisher publisher = new DefaultEventPublisher(List.of(first::add, second::add));
        TurnEvent event = TurnEvents.failed("trace-1", "conv-1", "失败", null);

        publisher.publish(event);

        assertThat(first).containsExactly(event);
        assertThat(second).containsExactly(event);
        assertThat(event.status()).isEqualTo(TurnStatus.FAILED);
    }

    @Test
    void publish_oneSinkFailureDoesNotStopOthers() {
        List<TurnEvent> second = new ArrayList<>();
        EventSink failing = event -> {
            throw new IllegalStateException("sink down");
        };
        DefaultEventPublisher publisher = new DefaultEventPublisher(List.of(failing, second::add));
        TurnEvent event = TurnEvents.failed("trace-1", "conv-1", "失败", null);

        publisher.publish(event);

        assertThat(second).containsExactly(event);
    }
}
