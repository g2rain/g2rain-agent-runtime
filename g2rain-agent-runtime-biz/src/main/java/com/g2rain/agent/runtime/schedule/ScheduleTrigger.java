package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ScheduleTaskStatus;
import com.g2rain.agent.runtime.enums.ScheduleType;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.utils.Strings;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.SchedulerClient.ScheduleOptions;
import com.github.kagkarlsson.scheduler.exceptions.TaskInstanceCurrentlyExecutingException;
import com.github.kagkarlsson.scheduler.exceptions.TaskInstanceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 业务表与 db-scheduler 实例的同步，以及下次执行时间、周期间隔校验。
 * <p>
 * 任务表是唯一事实来源。实例不存周期；正在执行或不存在时只记调试日志，由收口按任务表重算。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
@Slf4j
@Component
public class ScheduleTrigger {

    /**
     * 间隔校验向前取样的执行次数。
     * <p>算法取样数，不是业务上的次数上限；业务下限由配置 {@code min-interval} 传入。</p>
     */
    public static final int MIN_INTERVAL_SAMPLES = 24;

    /**
     * 调度客户端。延迟注入：执行任务 Bean 依赖本类，调度器启动又要先收集这些任务 Bean。
     */
    private final SchedulerClient schedulerClient;

    /**
     * 任务表。同步下次执行时间走忽略隔离的更新。
     */
    private final ScheduleTaskDao taskDao;

    /**
     * @param schedulerClient 调度客户端
     * @param taskDao         任务表
     */
    public ScheduleTrigger(@Lazy SchedulerClient schedulerClient, ScheduleTaskDao taskDao) {
        this.schedulerClient = schedulerClient;
        this.taskDao = taskDao;
    }

    /**
     * 按任务当前状态把调度实例排上下次，或取消。
     * <p>
     * 启用且算得出下次时间则排程（已存在则改期）并写入 {@code next_fire_at}；
     * 否则取消实例并清空 {@code next_fire_at}。正在执行、实例不存在只记调试日志。
     * </p>
     *
     * @param task 当前任务行；状态与周期字段以调用方传入的为准
     */
    public void sync(ScheduleTaskPo task) {
        Long id = task.getId();
        // 只有启用才计算下次；暂停、结束都走取消
        Instant next = Objects.equals(task.getStatus(), ScheduleTaskStatus.ACTIVE.name())
            ? nextFire(task, Instant.now()) : null;
        try {
            if (Objects.nonNull(next)) {
                // 实例 id 用任务主键；已有实例则改到新的下次时间
                schedulerClient.schedule(
                    ScheduleConfiguration.FIRE.instance(String.valueOf(id)).build(),
                    next,
                    ScheduleOptions.defaultOptions().whenExistsReschedule());
                // 展示用的下次时间与刚排上的时刻一致，记到秒
                taskDao.updateNextFire(id, toLocal(next));
                return;
            }
            // 没有下次：取消调度实例。实例本来就没有时由下面的分支记下
            schedulerClient.cancel(ScheduleConfiguration.FIRE.instanceId(String.valueOf(id)));
            taskDao.updateNextFire(id, null);
        } catch (TaskInstanceCurrentlyExecutingException ex) {
            // 正在执行的实例改不了；这次执行结束时 advance 会按任务表重算
            log.debug("schedule instance executing taskId={}", id);
        } catch (TaskInstanceNotFoundException ex) {
            // 取消一个已经不在的实例：调度侧无需再做，展示用的下次时间仍清掉
            log.debug("schedule instance not found taskId={}", id);
            if (Objects.isNull(next)) {
                taskDao.updateNextFire(id, null);
            }
        }
    }

    /**
     * 计算严格晚于 {@code after} 的下一次执行时刻。
     * <p>
     * CRON 用任务时区上的 Spring 六段表达式（秒在首位）；ONCE 的 {@code run_at} 按服务端时区理解。
     * 类型对不上、表达式或时间缺失、或已经没有下一次时返回空。
     * </p>
     *
     * @param task  任务行
     * @param after 这个时刻之后；不含该时刻本身
     * @return 下次执行时刻；没有则为空
     */
    public static @Nullable Instant nextFire(ScheduleTaskPo task, Instant after) {
        if (Objects.equals(task.getScheduleType(), ScheduleType.CRON.name())) {
            return nextCron(task.getCronExpr(), task.getTimeZone(), after);
        }
        if (Objects.equals(task.getScheduleType(), ScheduleType.ONCE.name())) {
            return nextOnce(task.getRunAt(), after);
        }
        // 未识别的调度类型不当成还有下次
        return null;
    }

    /**
     * 从当前时刻起连续取 {@link #MIN_INTERVAL_SAMPLES} 次执行时间，任一相邻间隔短于 {@code min} 则拒绝。
     *
     * @param cron 六段 CRON，秒在首位
     * @param zone 表达式使用的时区
     * @param min  相邻两次的最小间隔
     */
    public static void requireInterval(String cron, ZoneId zone, Duration min) {
        // 算法取样数，不是业务限值：只检查这段窗口里的相邻间隔
        CronExpression expression = CronExpression.parse(cron);
        ZonedDateTime start = ZonedDateTime.now(zone);
        // 第一次是窗口里的第一次执行，还没有前一次可比
        ZonedDateTime previous = expression.next(start);
        if (Objects.isNull(previous)) {
            return;
        }
        for (int sample = 1; sample < MIN_INTERVAL_SAMPLES; sample++) {
            ZonedDateTime next = expression.next(previous);
            // 表达式在窗口内已经没有更多触发点，已见间隔都够长
            if (Objects.isNull(next)) {
                return;
            }
            // 短于下限即拒绝；等于下限可以通过
            if (Duration.between(previous, next).compareTo(min) < 0) {
                throw new BusinessException(RuntimeErrorCode.SCHEDULE_INTERVAL_TOO_SHORT, min.toMinutes());
            }
            previous = next;
        }
    }

    /**
     * CRON 的下一次。表达式或时区为空时没有下次。
     *
     * @param cron     表达式；可空
     * @param timeZone IANA 时区；可空
     * @param after    这个时刻之后
     * @return 下次时刻；没有则为空
     */
    private static @Nullable Instant nextCron(@Nullable String cron, @Nullable String timeZone, Instant after) {
        if (Strings.isBlank(cron) || Strings.isBlank(timeZone)) {
            return null;
        }
        // next 不含入参那个时刻，跨时区按任务时区的墙上时间匹配
        ZonedDateTime next = CronExpression.parse(cron).next(after.atZone(ZoneId.of(timeZone)));
        return Objects.isNull(next) ? null : next.toInstant();
    }

    /**
     * ONCE：{@code run_at} 是服务端时区的本地时间，晚于 {@code after} 才返回。
     *
     * @param runAt 计划时间；可空
     * @param after 这个时刻之后
     * @return 计划时刻；已过或缺失则为空
     */
    private static @Nullable Instant nextOnce(@Nullable LocalDateTime runAt, Instant after) {
        if (Objects.isNull(runAt)) {
            return null;
        }
        // 表内本地时间按服务端时区换成时刻
        Instant instant = runAt.atZone(ZoneId.systemDefault()).toInstant();
        return instant.isAfter(after) ? instant : null;
    }

    /**
     * 时刻换成表内本地时间。列是秒级，先截到秒。
     *
     * @param instant 时刻
     * @return 服务端时区的本地时间
     */
    public static LocalDateTime toLocal(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.SECONDS), ZoneId.systemDefault());
    }
}
