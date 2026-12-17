package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionOperations;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.helper.CustomTask;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.FixedDelay;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Instant;
import java.util.Objects;

/**
 * db-scheduler 的两个任务：到点执行，以及挂死记录与过期执行记录的扫尾。
 * <p>
 * 执行实例不带周期数据，下次时间在收口时按业务表重算。死执行只记中断再推进，不复活重跑。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
@Configuration
public class ScheduleConfiguration {

    /**
     * 到点执行任务名。实例 id 为 {@code schedule_task.id} 的十进制文本，无任务数据。
     */
    public static final TaskDescriptor<Void> FIRE = TaskDescriptor.of("g2rain-schedule-fire");

    /**
     * 扫尾任务名。集群内同一时刻只有一个节点执行。
     */
    private static final String SWEEP = "g2rain-schedule-sweep";

    /**
     * 媒体生成轮询任务名。集群内同一时刻只有一个节点执行。
     */
    private static final String MEDIA_POLL = "g2rain-media-generation-poll";

    /**
     * 到点执行任务。
     * <p>
     * {@code execute} 调 {@link ScheduleRunner#fire} 后把推进交给收口；{@code onFailure} 只兜底推进
     * （{@code fire} 内部不向外抛）；{@code onDeadExecution} 先把仍在跑的记录收成中断，再推进。
     * </p>
     *
     * @param runner 执行编排
     * @return 自定义一次性任务定义
     */
    @Bean
    public CustomTask<Void> scheduleFireTask(ScheduleRunner runner) {
        // 失败与死执行都按业务表推进，替换缺省的失败重试和死执行复活
        return Tasks.custom(FIRE)
            .onFailure((complete, ops) -> advance(complete, ops, runner))
            .onDeadExecution((complete, ops) -> {
                // 该次计划时间上仍为执行中的记录收成节点中断
                runner.interrupted(taskId(complete), complete.getExecution().getExecutionTime());
                // 不按原计划重跑，下次时间仍以任务表为准
                advance(complete, ops, runner);
            })
            .execute((instance, context) -> {
                // 实例 id 即任务主键；执行时刻即本次计划触发时间
                runner.fire(Long.valueOf(instance.getId()), context.getExecution().getExecutionTime());
                // fire 已吞掉异常；收口只决定下一次或停止
                return (complete, ops) -> advance(complete, ops, runner);
            });
    }

    /**
     * 扫尾任务：挂死的执行记录收成超时，并删掉超过保留期的记录。
     *
     * @param runner     执行编排
     * @param properties 扫尾间隔取 {@code schedule.sweep-interval}
     * @return 固定延迟的周期任务
     */
    @Bean
    public RecurringTask<Void> scheduleSweepTask(ScheduleRunner runner, RuntimeProperties properties) {
        // 间隔在启动时读入；改配置后下次启动生效
        return Tasks.recurring(SWEEP, FixedDelay.of(properties.getSchedule().getSweepInterval()))
            .execute((_, _) -> runner.sweep());
    }

    /**
     * 媒体生成轮询：按间隔查询 {@code GENERATING} 记录并更新状态。
     *
     * @param runner     轮询执行
     * @param properties 间隔取 {@code media.poll-interval}
     * @return 固定延迟的周期任务
     */
    @Bean
    public RecurringTask<Void> mediaGenerationPollTask(MediaGenerationPollRunner runner,
                                                       RuntimeProperties properties) {
        return Tasks.recurring(MEDIA_POLL, FixedDelay.of(properties.getMedia().getPollInterval()))
            .execute((_, _) -> runner.poll());
    }

    /**
     * 按任务表决定这次调度实例的去向：还有下次就改期，否则停掉。
     *
     * @param complete 本次执行结论
     * @param ops      调度实例的收口操作
     * @param runner   用来重读任务并计算下次时间
     */
    private static void advance(ExecutionComplete complete, ExecutionOperations<Void> ops, ScheduleRunner runner) {
        // 重读任务；非启用或算不出下次时间时得到空
        Instant next = runner.nextFire(taskId(complete));
        if (Objects.nonNull(next)) {
            // 完成当前这次，并把同一实例排到下次
            ops.reschedule(complete, next);
            return;
        }
        // 没有下次：从调度表去掉，不保留空转实例
        ops.stop();
    }

    /**
     * 从本次执行取出任务主键。
     *
     * @param complete 本次执行结论
     * @return {@code schedule_task.id}
     */
    private static Long taskId(ExecutionComplete complete) {
        // 实例 id 在排程时写成任务主键的十进制文本
        return Long.valueOf(complete.getExecution().getId());
    }
}
