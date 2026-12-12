package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.enums.NotifyChannel;
import com.g2rain.agent.runtime.enums.ScheduleRunStatus;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ScheduleNotifyDispatcher} 按渠道分发，单个失败不影响其余渠道。
 *
 * @author alpha
 * @since 2026/12/12
 */
class ScheduleNotifyDispatcherTest {

    @Test
    void noNotifiers_ignoresEvent() {
        ScheduleRunFinished event = event(NotifyChannel.EMAIL, NotifyChannel.SMS);

        assertDoesNotThrow(() -> new ScheduleNotifyDispatcher(List.of()).onFinished(event));
    }

    @Test
    void oneNotifierThrows_othersStillCalled() {
        ScheduleNotifier email = notifier(NotifyChannel.EMAIL);
        ScheduleNotifier sms = notifier(NotifyChannel.SMS);
        doThrow(new IllegalStateException("down")).when(email).notify(any());
        ScheduleNotifyDispatcher dispatcher = new ScheduleNotifyDispatcher(List.of(email, sms));
        ScheduleRunFinished event = event(NotifyChannel.EMAIL, NotifyChannel.SMS);

        dispatcher.onFinished(event);

        verify(email).notify(event);
        verify(sms).notify(event);
    }

    @Test
    void duplicateChannel_rejected() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
            () -> new ScheduleNotifyDispatcher(List.of(notifier(NotifyChannel.EMAIL), notifier(NotifyChannel.EMAIL))));

        assertTrue(ex.getMessage().contains("duplicate ScheduleNotifier for channel EMAIL"));
    }

    private static ScheduleNotifier notifier(NotifyChannel channel) {
        ScheduleNotifier notifier = mock(ScheduleNotifier.class);
        when(notifier.channel()).thenReturn(channel);
        return notifier;
    }

    private static ScheduleRunFinished event(NotifyChannel... channels) {
        return new ScheduleRunFinished(1L, 2L, 3L, "日报", 4L, ScheduleRunStatus.DONE, "conv-1", null, "ok",
            List.of(channels));
    }
}
