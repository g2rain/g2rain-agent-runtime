package com.g2rain.agent.runtime.engine.store;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.event.TurnEvent;
import com.g2rain.agent.runtime.event.TurnEventType;
import com.g2rain.agent.runtime.support.RedisKeys;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import com.g2rain.data.redis.StringRedisHelper;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本轮 SSE 事件日志：写入 Redis Stream，供断线后续传补发与跟随。
 *
 * <p>每条 entry 存 {@code type} 与事件 JSON {@code data}；entry id 即事件 id。
 * RESULT 后缩短保留时长，并在活动轮次键值匹配本 traceId 时删除活动标记。</p>
 *
 * @author alpha
 * @since 2026/12/11
 */
@Slf4j
@Component
public class TurnEventLog {

    /**
     * Stream 字段：事件类型名。
     */
    private static final String FIELD_TYPE = "type";

    /**
     * Stream 字段：事件 JSON。
     */
    private static final String FIELD_DATA = "data";

    /**
     * 活动轮次键值匹配时才删除，保证比较与删除原子。
     */
    private static final String DELETE_IF_MATCH = """
        if redis.call('GET', KEYS[1]) == ARGV[1] then
          return redis.call('DEL', KEYS[1])
        end
        return 0
        """;

    /**
     * JSON 编解码：写入与读回事件体。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * Redis 助手；Stream 经 {@link StringRedisHelper#stringRedisTemplate()} 操作。
     */
    private final StringRedisHelper redis;

    /**
     * 流长度、保留与安全过期配置。
     */
    private final RuntimeProperties.Stream stream;

    /**
     * 活动轮次比较删除脚本。
     */
    private final RedisScript<Long> deleteIfMatch;

    /**
     * 本进程已为哪些 traceId 写过 {@link RedisKeys#ACTIVE_TURN}；本轮结束时清除。
     */
    private final Set<String> activeTurnWritten = ConcurrentHashMap.newKeySet();

    /**
     * @param redis             Redis 助手
     * @param runtimeProperties 运行时配置
     */
    public TurnEventLog(StringRedisHelper redis, RuntimeProperties runtimeProperties) {
        this.redis = redis;
        this.stream = runtimeProperties.getStream();
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptText(DELETE_IF_MATCH);
        script.setResultType(Long.class);
        this.deleteIfMatch = script;
    }

    /**
     * 追加一条事件到本轮 Stream，返回 entry id。
     *
     * <p>{@code XADD}、过期与（若需）活动轮次写入走 pipeline。非 RESULT 设 {@code maxLifetime}，
     * RESULT 设 {@code retention}。活动轮次每 traceId 只写一次；RESULT 后按值匹配删除并清本进程标记。</p>
     *
     * @param event 待追加事件（不含 eventId）
     * @return Redis Stream entry id
     */
    public String append(TurnEvent event) {
        // Stream 键按本轮 traceId
        String streamKey = RedisKeys.EVENTS.format(event.traceId());
        String conversationId = event.conversationId();
        // 本轮首次出现会话 id 时才写活动轮次；失败则撤回标记以便重试
        boolean writeActive = Strings.isNotBlank(conversationId) && activeTurnWritten.add(event.traceId());
        MapRecord<String, String, String> record = StreamRecords
            .string(Map.of(FIELD_TYPE, event.type().name(), FIELD_DATA, Objects.requireNonNull(JSON.obj2str(event))))
            .withStreamKey(streamKey);
        // MAXLEN ~ 近似裁剪，避免单轮事件无限膨胀
        RedisStreamCommands.XAddOptions options = RedisStreamCommands.XAddOptions.trim(
            RedisStreamCommands.TrimOptions.maxLen(stream.getMaxLen()).approximate());
        // RESULT 收口用短保留，其余用安全过期（含首条）
        Duration ttl = event.type() == TurnEventType.RESULT ? stream.getRetention() : stream.getMaxLifetime();
        List<Object> results;
        try {
            results = redis.stringRedisTemplate().executePipelined(new SessionCallback<>() {
                @Override
                @SuppressWarnings("unchecked")
                public Object execute(RedisOperations operations) {
                    // XADD 拿 entry id
                    operations.opsForStream().add(record, options);
                    // 统一设过期：非 RESULT 刷新 maxLifetime，RESULT 改为 retention
                    operations.expire(streamKey, ttl);
                    // 本轮第一次有 conversationId 时登记活动轮次
                    if (writeActive) {
                        operations.opsForValue().set(
                            RedisKeys.ACTIVE_TURN.format(conversationId), event.traceId(), stream.getMaxLifetime());
                    }
                    // pipeline 忽略本返回值，结果取自各命令回执；勿返回 null（包内 @NullMarked）
                    return Boolean.TRUE;
                }
            });
        } catch (RuntimeException ex) {
            // pipeline 失败：撤回本进程活动标记，下次还可再写
            if (writeActive) {
                activeTurnWritten.remove(event.traceId());
            }
            throw ex;
        }
        RecordId recordId = (RecordId) Objects.requireNonNull(results.getFirst());
        // RESULT：清活动轮次（值匹配才删）并清本进程标记
        if (event.type() == TurnEventType.RESULT) {
            activeTurnWritten.remove(event.traceId());
            if (Strings.isNotBlank(conversationId)) {
                redis.execute(deleteIfMatch, List.of(RedisKeys.ACTIVE_TURN.format(conversationId)), event.traceId());
            }
        }
        return recordId.getValue();
    }

    /**
     * 读会话当前进行中的 traceId。
     *
     * @param conversationId 会话 id
     * @return 进行中的 traceId；无则空
     */
    public @Nullable String activeTrace(String conversationId) {
        return redis.get(RedisKeys.ACTIVE_TURN.format(conversationId));
    }

    /**
     * 本轮事件 Stream 是否仍存在。
     *
     * @param traceId 本轮追踪号
     * @return 存在为 {@code true}
     */
    public boolean exists(String traceId) {
        return Boolean.TRUE.equals(redis.exists(RedisKeys.EVENTS.format(traceId)));
    }

    /**
     * 取 {@code lastEventId} 之后（不含）的事件；空 id 则从头。
     *
     * @param traceId     本轮追踪号
     * @param lastEventId 上次已收到的 entry id；可空
     * @return 按 Stream 顺序的事件列表（已填 eventId）
     */
    public List<TurnEvent> after(String traceId, @Nullable String lastEventId) {
        String streamKey = RedisKeys.EVENTS.format(traceId);
        // 空游标从头；有 id 时用开区间下界，不含该条
        Range<String> range = Strings.isBlank(lastEventId)
            ? Range.unbounded()
            : Range.from(Range.Bound.exclusive(lastEventId)).to(Range.Bound.unbounded());
        List<MapRecord<String, Object, Object>> records = redis.stringRedisTemplate().opsForStream().range(streamKey, range);
        // 键不存在或无条目时 range 可能返回 null
        if (Objects.isNull(records) || records.isEmpty()) {
            return List.of();
        }
        List<TurnEvent> events = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> entry : records) {
            Object raw = entry.getValue().get(FIELD_DATA);
            // 字段缺失或非字符串则跳过
            if (!(raw instanceof String data) || Strings.isBlank(data)) {
                log.warn("[TurnEventLog] skip entry missing data stream={} id={} rawType={}",
                    streamKey, entry.getId(), Objects.isNull(raw) ? "null" : raw.getClass().getName());
                continue;
            }
            TurnEvent parsed = JSON.str2obj(data, TurnEvent.class);
            // 反序列化失败跳过该条，避免整批续传中断
            if (Objects.isNull(parsed)) {
                log.warn("[TurnEventLog] skip entry bad json stream={} id={}", streamKey, entry.getId());
                continue;
            }
            // entry id 即对外 eventId
            events.add(parsed.withEventId(entry.getId().getValue()));
        }
        return List.copyOf(events);
    }
}
