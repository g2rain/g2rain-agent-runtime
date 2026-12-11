package com.g2rain.agent.runtime.engine.store;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.event.TurnEvent;
import com.g2rain.agent.runtime.event.TurnEventType;
import com.g2rain.agent.runtime.event.TurnEvents;
import com.g2rain.agent.runtime.support.RedisKeys;
import com.g2rain.data.redis.StringRedisHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TurnEventLog}：pipeline 写入、活动轮次只写一次、after 不含游标本身。
 *
 * @author alpha
 * @since 2026/12/11
 */
class TurnEventLogTest {

    private StringRedisHelper redis;
    private StringRedisTemplate template;
    private StreamOperations<String, Object, Object> streams;
    private ValueOperations<String, String> values;
    private TurnEventLog log;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisHelper.class);
        template = mock(StringRedisTemplate.class);
        streams = mock(StreamOperations.class);
        values = mock(ValueOperations.class);
        when(redis.stringRedisTemplate()).thenReturn(template);
        when(template.opsForStream()).thenReturn(streams);
        when(template.opsForValue()).thenReturn(values);
        // pipeline：执行 callback，并把 stream.add 的返回值放进结果列表
        when(template.executePipelined(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback<?> callback = invocation.getArgument(0);
            RedisOperations<String, String> operations = mock(RedisOperations.class);
            when(operations.opsForStream()).thenReturn(streams);
            when(operations.opsForValue()).thenReturn(values);
            when(streams.add(any(MapRecord.class), any())).thenReturn(RecordId.of("1000-0"));
            callback.execute(operations);
            List<Object> results = new ArrayList<>();
            results.add(RecordId.of("1000-0"));
            return results;
        });
        log = new TurnEventLog(redis, new RuntimeProperties());
    }

    @Test
    void append_result_setsRetentionAndDeletesActiveTurnWhenMatched() {
        TurnEvent event = TurnEvents.failed("trace-1", "conv-1", "失败", null);

        String id = log.append(event);

        assertThat(id).isEqualTo("1000-0");
        verify(template).executePipelined(any(SessionCallback.class));
        verify(redis).execute(any(RedisScript.class), eq(List.of(RedisKeys.ACTIVE_TURN.format("conv-1"))),
            eq("trace-1"));
    }

    @Test
    void append_writesActiveTurnOnlyOncePerTrace() {
        TurnEvent first = new TurnEvent(TurnEventType.TITLE, "conv-1", "标题", null,
            List.of(), List.of(), null, null, null, null, "trace-1", null, null, null);
        TurnEvent second = new TurnEvent(TurnEventType.PROGRESS, "conv-1", null, null,
            List.of(), List.of(), null, null, null, null, "trace-1", null, null, null);

        log.append(first);
        log.append(second);

        // pipeline 两次；活动轮次 set 只在第一次 callback 里调用一次
        verify(template, times(2)).executePipelined(any(SessionCallback.class));
        verify(values, times(1)).set(eq(RedisKeys.ACTIVE_TURN.format("conv-1")), eq("trace-1"),
            eq(Duration.ofHours(2)));
        verify(redis, never()).execute(any(RedisScript.class), anyList(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void after_excludesLastEventId() {
        TurnEvent stored = new TurnEvent(TurnEventType.TITLE, "conv-1", "标题", null,
            List.of(), List.of(), null, null, null, null, "trace-1", null, null, null);
        String json = com.g2rain.common.json.JsonCodecFactory.instance().obj2str(stored);
        MapRecord<String, String, String> entry = StreamRecords
            .string(Map.of("type", "TITLE", "data", json))
            .withId(RecordId.of("1002-0"))
            .withStreamKey(RedisKeys.EVENTS.format("trace-1"));
        when(streams.range(eq(RedisKeys.EVENTS.format("trace-1")), any(Range.class)))
            .thenReturn(List.of(entry));

        List<TurnEvent> events = log.after("trace-1", "1001-0");

        assertThat(events).hasSize(1);
        assertThat(events.getFirst().eventId()).isEqualTo("1002-0");
        ArgumentCaptor<Range<String>> rangeCaptor = ArgumentCaptor.forClass(Range.class);
        verify(streams).range(eq(RedisKeys.EVENTS.format("trace-1")), rangeCaptor.capture());
        Range.Bound<String> lower = rangeCaptor.getValue().getLowerBound();
        assertThat(lower.isInclusive()).isFalse();
        assertThat(lower.getValue()).contains("1001-0");
    }

    @Test
    void activeTrace_and_exists() {
        when(redis.get(RedisKeys.ACTIVE_TURN.format("conv-1"))).thenReturn("trace-1");
        when(redis.exists(RedisKeys.EVENTS.format("trace-1"))).thenReturn(true);

        assertThat(log.activeTrace("conv-1")).isEqualTo("trace-1");
        assertThat(log.exists("trace-1")).isTrue();
    }
}
