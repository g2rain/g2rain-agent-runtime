package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.ScheduleRunDao;
import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleRunPo;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleRunSelectDto;
import com.g2rain.agent.runtime.domain.state.TurnStatus;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.TurnResult;
import com.g2rain.agent.runtime.enums.NotifyChannel;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ScheduleRunStatus;
import com.g2rain.agent.runtime.enums.ScheduleSkipReason;
import com.g2rain.agent.runtime.enums.ScheduleTaskStatus;
import com.g2rain.agent.runtime.enums.ScheduleType;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.service.ConversationService;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.ErrorKind;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.id.IdGenerator;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.utils.Strings;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 定时任务的单次执行：到点触发、立即执行、死执行收口和扫尾。
 * <p>
 * 调度线程与扫尾没有用户上下文，读写都走忽略隔离的方法，机构取自任务行。
 * 调 Basis 在后端上下文里，{@code send} 只在创建者上下文里。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduleRunner {

    /**
     * 定时执行写入本轮请求的渠道。
     */
    private static final String CHANNEL = "schedule";

    /**
     * 会话标题中的日期格式：触发时刻在任务时区下的日历日。
     */
    private static final DateTimeFormatter TITLE_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /**
     * 身份失效的错误类别。命中后本条失败并暂停任务。
     */
    private static final Set<ErrorKind> IDENTITY_KINDS = EnumSet.of(
        ErrorKind.UNAUTHENTICATED,
        ErrorKind.PERMISSION_DENIED,
        ErrorKind.NOT_FOUND,
        ErrorKind.INVALID_ARGUMENT,
        ErrorKind.FAILED_PRECONDITION
    );

    /**
     * 解析 {@code notify_channels}。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 任务表。状态、触发次数、下次时间都走忽略隔离的更新。
     */
    private final ScheduleTaskDao taskDao;

    /**
     * 执行记录。插入、收口、扫尾都走忽略隔离的方法。
     */
    private final ScheduleRunDao runDao;

    /**
     * 暂停或结束任务后，按任务表同步调度实例。
     */
    private final ScheduleTrigger trigger;

    /**
     * 到点时把身份锚点换成创建者上下文。
     */
    private final OwnerContextResolver owners;

    /**
     * 在创建者上下文里跑一轮对话。
     */
    private final ConversationService conversationService;

    /**
     * 执行记录收口后发布结束事件。
     */
    private final ApplicationEventPublisher events;

    /**
     * 执行记录主键。
     */
    private final IdGenerator idGenerator;

    /**
     * 宽限、超时、连续失败上限、保留期。
     */
    private final RuntimeProperties properties;

    /**
     * 调度线程的到点入口。内部捕获全部异常，不抛回 db-scheduler。
     * <p>{@code ONCE} 任务在校验启用之后、判断是否错过之前改为 {@code ENDED}，
     * 因此正常执行、错过与重叠跳过都会结束任务；立即执行不经本方法，不影响原计划。</p>
     *
     * @param taskId 任务主键，即调度实例 id
     * @param fireAt 本次计划触发时刻
     */
    public void fire(Long taskId, Instant fireAt) {
        try {
            // 调度线程没有用户上下文，按主键读任务
            ScheduleTaskPo task = taskDao.selectByIdWithoutIsolation(taskId);
            // 任务不存在或已不是启用：结束。收口时 advance 会停掉实例
            if (Objects.isNull(task) || !Objects.equals(task.getStatus(), ScheduleTaskStatus.ACTIVE.name())) {
                return;
            }
            // 只执行一次：到点触发即结束，避免错过或重叠后仍显示启用
            if (Objects.equals(task.getScheduleType(), ScheduleType.ONCE.name())) {
                taskDao.updateStatus(task.getId(), ScheduleTaskStatus.ENDED.name(), null);
            }
            Duration late = Duration.between(fireAt, Instant.now());
            // 晚于补跑宽限：记一条错过，不再补跑这次
            if (late.compareTo(properties.getSchedule().getMisfireGrace()) > 0) {
                insert(newRun(task, fireAt, ScheduleRunStatus.SKIPPED, ScheduleSkipReason.MISSED));
                return;
            }
            execute(task, fireAt);
        } catch (Exception ex) {
            // 吞掉异常，避免调度器按失败再重试一遍同一时刻
            log.error("schedule fire failed taskId={} fireAt={}", taskId, fireAt, ex);
        }
    }

    /**
     * 执行一次。到点触发和立即执行共用。
     * <p>
     * 同一任务同一触发时刻只插入一条；同任务另有执行中的记录则本条记重叠跳过。
     * 身份失效会暂停任务。其他失败只记本条，并计入连续失败。
     * {@code ONCE} 是否结束由 {@link #fire} 决定；本方法不改任务状态。
     * </p>
     *
     * @param task   任务行
     * @param fireAt 本次计划触发时刻；立即执行时为当前时间截到秒
     */
    public void execute(ScheduleTaskPo task, Instant fireAt) {
        ScheduleRunPo run = newRun(task, fireAt, ScheduleRunStatus.RUNNING, null);
        // 唯一键冲突说明别的节点已经在执行这一时刻
        if (!insert(run)) {
            return;
        }
        // 插入之后仍能看到别的执行中记录，本条让路
        if (listRunning(task.getId(), null).size() > 1) {
            settle(task, run, ScheduleRunStatus.SKIPPED, null, null, ScheduleSkipReason.OVERLAP.name(), null, false);
            return;
        }
        // 记一次触发；ONCE 的结束状态只在 fire 里写
        taskDao.markFired(task.getId(), ScheduleTrigger.toLocal(fireAt));
        PrincipalContext ctx;
        try {
            ctx = owners.resolve(task, run.getTraceId());
        } catch (BusinessException ex) {
            if (identityInvalid(ex)) {
                failIdentity(task, run, ex);
                return;
            }
            // Basis 不可用等：本条失败，不暂停，计入连续失败
            settle(task, run, ScheduleRunStatus.FAILED, null, ex.getErrorCode(), null, null, true);
            return;
        } catch (Exception ex) {
            settle(task, run, ScheduleRunStatus.FAILED, null, errorCode(ex), null, null, true);
            return;
        }
        // 标记挂在上下文对象上，随后 send 以及它拉起的虚拟线程都能读到
        ctx.putAttribute(RuntimeUtils.UNATTENDED, true);
        try {
            TurnResult result = PrincipalContextHolder.callWith(ctx, () -> send(task, fireAt));
            apply(task, run, result);
        } catch (Exception ex) {
            // 对话入口抛出的异常收成失败，错误码取业务码，没有则用内部错误
            settle(task, run, ScheduleRunStatus.FAILED, null, errorCode(ex), null, null, true);
        }
    }

    /**
     * 受理立即执行。调用线程只负责拉起虚拟线程，不等本轮结束。
     * <p>新虚拟线程不继承请求上下文，执行过程只用复核得到的创建者上下文。</p>
     *
     * @param task 已由调用方校验过的任务
     */
    public void runNow(ScheduleTaskPo task) {
        Thread.ofVirtual().start(() -> execute(task, Instant.now().truncatedTo(ChronoUnit.SECONDS)));
    }

    /**
     * 重读任务并给出下次执行时刻，同时回写 {@code next_fire_at}。
     * <p>非启用，或启用但算不出下次时，清空下次时间并返回空。</p>
     *
     * @param taskId 任务主键
     * @return 下次时刻；应停止调度时为空
     */
    public @Nullable Instant nextFire(Long taskId) {
        ScheduleTaskPo task = taskDao.selectByIdWithoutIsolation(taskId);
        if (Objects.isNull(task) || !Objects.equals(task.getStatus(), ScheduleTaskStatus.ACTIVE.name())) {
            if (Objects.nonNull(task)) {
                taskDao.updateNextFire(taskId, null);
            }
            return null;
        }
        Instant next = ScheduleTrigger.nextFire(task, Instant.now());
        // 空值写入会清空列，供页面不再显示下次时间
        taskDao.updateNextFire(taskId, Objects.isNull(next) ? null : ScheduleTrigger.toLocal(next));
        return next;
    }

    /**
     * 死执行：该触发时刻仍为执行中的记录收成节点中断，并发布结束事件。
     *
     * @param taskId 任务主键
     * @param fireAt 这次执行的计划时刻
     */
    public void interrupted(Long taskId, Instant fireAt) {
        listRunning(taskId, fireAt).forEach(run -> closeFailed(run, RuntimeErrorCode.SCHEDULE_RUN_INTERRUPTED.code()));
    }

    /**
     * 扫尾：超时仍在执行的记录收成失败，并删掉超过保留期的执行记录。
     */
    public void sweep() {
        LocalDateTime startedBefore = Moments.now().minus(properties.getSchedule().getRunTimeout());
        runDao.selectStale(startedBefore)
            .forEach(run -> closeFailed(run, RuntimeErrorCode.SCHEDULE_RUN_TIMEOUT.code()));
        // 按创建时间物理删除，保留期内的记录留下
        runDao.deleteBefore(Moments.now().minus(properties.getSchedule().getRunRetention()));
    }

    /**
     * 在创建者上下文里组请求并跑一轮。标题在这里取，语言随锚点。
     *
     * @param task   任务行
     * @param fireAt 触发时刻，用来格式化标题中的日期
     * @return 本轮结果
     */
    private TurnResult send(ScheduleTaskPo task, Instant fireAt) {
        TurnRequest request = new TurnRequest();
        request.setChannel(CHANNEL); // 固定渠道，区别于页面会话
        request.setAgentId(task.getAgentId());
        request.setUserInput(task.getPrompt());
        request.setTimeZone(task.getTimeZone());
        // 日期是触发时刻在任务时区下的日历日，不带会话 id，由对话侧开新会话
        String date = fireAt.atZone(ZoneId.of(task.getTimeZone())).format(TITLE_DATE_FMT);
        request.setTitle(RuntimeMessage.SCHEDULE_TITLE.text("task", task.getTaskName(), "date", date));
        return conversationService.send(request);
    }

    /**
     * 把本轮结论写成执行记录的收口状态。
     *
     * @param task   任务行
     * @param run    本次执行记录
     * @param result 本轮结果
     */
    private void apply(ScheduleTaskPo task, ScheduleRunPo run, TurnResult result) {
        settle(task, run, runStatusOf(result.getStatus()), result.getConversationId(), result.getErrorCode(), null,
            result.getContent(), true);
    }

    /**
     * 将本轮 {@link TurnStatus} 映射为执行记录状态。
     *
     * @param status 本轮状态
     * @return 执行记录状态
     */
    private static ScheduleRunStatus runStatusOf(TurnStatus status) {
        return switch (status) {
            case DONE, CANCELLED -> ScheduleRunStatus.DONE;
            case WAITING -> ScheduleRunStatus.WAITING;
            case FAILED -> ScheduleRunStatus.FAILED;
        };
    }

    /**
     * 身份失效：本条记 Basis 的错误码，任务暂停并同步调度实例。
     *
     * @param task 任务行
     * @param run  本次执行记录
     * @param ex   Basis 或通行证校验抛出的业务异常
     */
    private void failIdentity(ScheduleTaskPo task, ScheduleRunPo run, BusinessException ex) {
        String code = ex.getErrorCode();
        int rows = finish(run, ScheduleRunStatus.FAILED, null, code, null);
        // 暂停原因记 Basis 的码，调度实例随任务状态取消
        pause(task, code);
        if (rows > 0) {
            publish(task, run, ScheduleRunStatus.FAILED, null, code, null);
        }
    }

    /**
     * 收口一条执行记录。影响行数为 0 时不发布事件。失败且 {@code countFailures} 时检查连续失败。
     *
     * @param task           任务行
     * @param run            本次执行记录
     * @param status         收口状态
     * @param conversationId 会话 id；可空
     * @param errorCode      错误码；可空
     * @param skipReason     跳过原因；可空
     * @param summary        本轮文案；可空
     * @param countFailures  本条失败是否计入连续失败
     */
    private void settle(ScheduleTaskPo task, ScheduleRunPo run, ScheduleRunStatus status,
                        @Nullable String conversationId, @Nullable String errorCode, @Nullable String skipReason,
                        @Nullable String summary, boolean countFailures) {
        int rows = finish(run, status, conversationId, errorCode, skipReason);
        // 已被扫尾或其他线程先写过，不再发事件、也不再按本条计失败
        if (rows == 0) {
            return;
        }
        if (countFailures && status == ScheduleRunStatus.FAILED) {
            pauseIfConsecutive(task);
        }
        if (status == ScheduleRunStatus.DONE || status == ScheduleRunStatus.WAITING
            || status == ScheduleRunStatus.FAILED) {
            publish(task, run, status, conversationId, errorCode, summary);
        }
    }

    /**
     * 最近连续失败达到上限则暂停，原因码为 {@link RuntimeErrorCode#SCHEDULE_FAILURES_EXCEEDED}。
     *
     * @param task 任务行
     */
    private void pauseIfConsecutive(ScheduleTaskPo task) {
        int max = properties.getSchedule().getMaxConsecutiveFailures();
        List<ScheduleRunPo> latest = runDao.selectLatestSettled(task.getId(), max);
        if (latest.size() != max) {
            return;
        }
        boolean allFailed = latest.stream()
            .allMatch(row -> Objects.equals(row.getStatus(), ScheduleRunStatus.FAILED.name()));
        if (allFailed) {
            pause(task, RuntimeErrorCode.SCHEDULE_FAILURES_EXCEEDED.code());
        }
    }

    /**
     * 把任务改为暂停，并用库里的最新行同步调度实例。
     *
     * @param task   任务行，用来取主键
     * @param reason 写入 {@code pause_reason} 的错误码
     */
    private void pause(ScheduleTaskPo task, String reason) {
        taskDao.updateStatus(task.getId(), ScheduleTaskStatus.PAUSED.name(), reason);
        ScheduleTaskPo latest = taskDao.selectByIdWithoutIsolation(task.getId());
        if (Objects.nonNull(latest)) {
            trigger.sync(latest);
        }
    }

    /**
     * 超时或中断：把仍为执行中的记录收成失败。行数已是 0 则不发布。
     *
     * @param run       仍为执行中的记录
     * @param errorCode 超时或中断的错误码
     */
    private void closeFailed(ScheduleRunPo run, String errorCode) {
        // 保留行上已有的会话和追踪号，收口语句会整列覆盖
        int rows = finish(run, ScheduleRunStatus.FAILED, run.getConversationId(), errorCode, null);
        if (rows == 0) {
            return;
        }
        ScheduleTaskPo task = taskDao.selectByIdWithoutIsolation(run.getTaskId());
        if (Objects.isNull(task)) {
            log.debug("schedule task missing when closing runId={}", run.getId());
            return;
        }
        publish(task, run, ScheduleRunStatus.FAILED, run.getConversationId(), errorCode, null);
    }

    /**
     * 条件更新仍为执行中的记录。
     *
     * @param run            执行记录，提供 id 与追踪号
     * @param status         收口状态
     * @param conversationId 会话 id；可空
     * @param errorCode      错误码；可空
     * @param skipReason     跳过原因；可空
     * @return 影响行数；0 表示已经不是执行中
     */
    private int finish(ScheduleRunPo run, ScheduleRunStatus status, @Nullable String conversationId,
                       @Nullable String errorCode, @Nullable String skipReason) {
        ScheduleRunPo update = new ScheduleRunPo();
        update.setId(run.getId());
        update.setStatus(status.name());
        update.setEndedAt(Moments.now()); // 收口时间用服务端当前时间
        update.setConversationId(conversationId);
        update.setTraceId(run.getTraceId()); // 插入时的追踪号原样留下
        update.setErrorCode(errorCode);
        update.setSkipReason(skipReason);
        return runDao.finishRunning(update);
    }

    /**
     * 发布执行结束事件。渠道解析失败时事件仍发，渠道列表为空。
     *
     * @param task           任务行
     * @param run            执行记录
     * @param status         收口状态
     * @param conversationId 会话 id；可空
     * @param errorCode      错误码；可空
     * @param summary        本轮文案；未跑到对话时为空
     */
    private void publish(ScheduleTaskPo task, ScheduleRunPo run, ScheduleRunStatus status,
                         @Nullable String conversationId, @Nullable String errorCode, @Nullable String summary) {
        events.publishEvent(new ScheduleRunFinished(
            task.getOrganId(),
            task.getUserId(),
            task.getId(),
            task.getTaskName(),
            run.getId(),
            status,
            conversationId,
            errorCode,
            summary,
            channels(task)
        ));
    }

    /**
     * 解析通知渠道。空白视为没有渠道；解析失败记警告并返回空列表。
     *
     * @param task 任务行
     * @return 渠道列表；不会是 null
     */
    private List<NotifyChannel> channels(ScheduleTaskPo task) {
        if (Strings.isBlank(task.getNotifyChannels())) {
            return List.of();
        }
        try {
            List<String> names = JSON.str2obj(task.getNotifyChannels(), new TypeReference<>() {
            });
            if (Collections.isEmpty(names)) {
                return List.of();
            }
            List<NotifyChannel> channels = new ArrayList<>(names.size());
            for (String name : names) {
                channels.add(NotifyChannel.valueOf(name));
            }
            return List.copyOf(channels);
        } catch (RuntimeException ex) {
            log.warn("schedule notify channels invalid taskId={}", task.getId(), ex);
            return List.of();
        }
    }

    /**
     * 插入执行记录。唯一键冲突时安静返回，不当成执行失败。
     *
     * @param run 待插入的行
     * @return 插入成功
     */
    private boolean insert(ScheduleRunPo run) {
        try {
            runDao.insertWithoutIsolation(run);
            return true;
        } catch (DuplicateKeyException ex) {
            log.debug("schedule run duplicate taskId={} fireAt={}", run.getTaskId(), run.getFireAt());
            return false;
        }
    }

    /**
     * 组装一条新的执行记录。机构取自任务，不读当前上下文。
     *
     * @param task       任务行
     * @param fireAt     计划触发时刻
     * @param status     初始状态
     * @param skipReason 跳过原因；执行中时为空
     * @return 尚未插入的行
     */
    private ScheduleRunPo newRun(ScheduleTaskPo task, Instant fireAt, ScheduleRunStatus status,
                                 @Nullable ScheduleSkipReason skipReason) {
        LocalDateTime now = Moments.now();
        ScheduleRunPo run = new ScheduleRunPo();
        run.setId(idGenerator.generateId());
        run.setOrganId(task.getOrganId()); // 隔离列写任务上的机构
        run.setTaskId(task.getId());
        run.setFireAt(ScheduleTrigger.toLocal(fireAt)); // 与按 fireAt 回查使用同一次截断
        run.setStatus(status.name());
        run.setTraceId(RuntimeUtils.uuid());
        run.setStartedAt(now);
        run.setCreateTime(now);
        run.setUpdateTime(now);
        run.setReadFlag((byte) 0); // 列非空，未读
        if (Objects.nonNull(skipReason)) {
            run.setEndedAt(now);
            run.setSkipReason(skipReason.name());
        }
        return run;
    }

    /**
     * 查询某任务仍在执行中的记录。{@code fireAt} 为空时不限制触发时刻。
     *
     * @param taskId 任务主键
     * @param fireAt 计划触发时刻；可空
     * @return 执行中的记录；查询没有结果时为空列表
     */
    private List<ScheduleRunPo> listRunning(Long taskId, @Nullable Instant fireAt) {
        ScheduleRunSelectDto query = new ScheduleRunSelectDto();
        query.setTaskId(taskId);
        query.setStatus(ScheduleRunStatus.RUNNING.name());
        if (Objects.nonNull(fireAt)) {
            query.setFireAt(ScheduleTrigger.toLocal(fireAt));
        }
        return runDao.selectListWithoutIsolation(query);
    }

    /**
     * 业务异常沿 cause 取错误码；没有则用系统内部错误码。
     *
     * @param ex 任意异常
     * @return 写入执行记录的错误码
     */
    private static String errorCode(Throwable ex) {
        String code = RuntimeUtils.businessCode(ex);
        return Objects.isNull(code) ? SystemErrorCode.SYSTEM_INTERNAL_ERROR.code() : code;
    }

    /**
     * 错误类别是否属于身份失效。
     *
     * @param ex 业务异常
     * @return 属于身份失效
     */
    private static boolean identityInvalid(BusinessException ex) {
        ErrorKind kind = ex.getErrorKind();
        return Objects.nonNull(kind) && IDENTITY_KINDS.contains(kind);
    }
}
