package com.g2rain.agent.runtime.service.impl;

import com.g2rain.agent.runtime.client.AgentProfiles;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.converter.ScheduleTaskConverter;
import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleTaskAddDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskEditDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskFormDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskSelectDto;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.enums.ScheduleTaskStatus;
import com.g2rain.agent.runtime.enums.ScheduleType;
import com.g2rain.agent.runtime.schedule.ScheduleRunner;
import com.g2rain.agent.runtime.schedule.ScheduleTrigger;
import com.g2rain.agent.runtime.service.ScheduleTaskService;
import com.g2rain.agent.runtime.vo.ScheduleTaskVo;
import com.g2rain.common.enums.SessionType;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.id.IdGenerator;
import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.utils.Asserts;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.utils.Strings;
import com.g2rain.common.validation.Validations;
import com.g2rain.common.web.PrincipalContextHolder;
import com.g2rain.mybatis.pagination.PageContext;
import com.g2rain.mybatis.pagination.model.Page;
import jakarta.annotation.Resource;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

/**
 * 定时任务表服务实现类
 * 表名: schedule_task
 *
 * @author G2rain Generator
 */
@Service(value = "scheduleTaskServiceImpl")
public class ScheduleTaskServiceImpl implements ScheduleTaskService {

    @Resource(name = "scheduleTaskDao")
    private ScheduleTaskDao scheduleTaskDao;

    @Resource
    private ScheduleTrigger scheduleTrigger;

    @Resource
    private ScheduleRunner scheduleRunner;

    @Resource
    private AgentProfiles agentProfiles;

    @Resource
    private RuntimeProperties runtimeProperties;

    private IdGenerator idGenerator;

    @Qualifier("idGenerator")
    @Autowired(required = false)
    public void setIdGenerator(IdGenerator idGenerator) {
        this.idGenerator = idGenerator;
    }

    @Override
    public List<ScheduleTaskVo> selectList(ScheduleTaskSelectDto selectDto) {
        return scheduleTaskDao.selectList(selectDto)
            .stream()
            .map(ScheduleTaskConverter.INSTANCE::po2vo)
            .toList();
    }

    @Override
    public PageData<ScheduleTaskVo> selectPage(PageSelectListDto<ScheduleTaskSelectDto> selectDto) {
        Page<ScheduleTaskPo> page = PageContext.of(selectDto.getPageNum(), selectDto.getPageSize(), () ->
            scheduleTaskDao.selectList(selectDto.getQuery())
        );
        List<ScheduleTaskVo> result = page.getResult()
            .stream()
            .map(ScheduleTaskConverter.INSTANCE::po2vo)
            .toList();
        return PageData.of(page.getPageNum(), page.getPageSize(), page.getTotal(), result);
    }

    /**
     * 新增数据。
     *
     * @param addDto 新增入参
     * @return 新增记录的主键
     */
    @Override
    public Long add(ScheduleTaskAddDto addDto) {
        return save(ScheduleTaskConverter.INSTANCE.add2dto(addDto));
    }

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param editDto 修改入参
     * @return 修改记录的主键
     */
    @Override
    public Long edit(ScheduleTaskEditDto editDto) {
        return save(ScheduleTaskConverter.INSTANCE.edit2dto(editDto));
    }

    @Override
    public Long save(ScheduleTaskDto dto) {
        Validations.validateSave(dto);

        // 转换 DTO 为 PO
        ScheduleTaskPo entity = ScheduleTaskConverter.INSTANCE.dto2po(dto);

        // 判断是新增还是更新
        Long id = entity.getId();
        if (Objects.isNull(id) || id == 0) {
            // 新增：使用IdGenerator生成主键
            entity.setId(idGenerator.generateId());
            LocalDateTime now = Moments.now();
            entity.setUpdateTime(now);
            entity.setCreateTime(now);
            int success = scheduleTaskDao.insert(entity);
            Asserts.greaterThan(success, 0, SystemErrorCode.CREATE_DATA_ERROR);
        } else {
            ScheduleTaskPo existing = scheduleTaskDao.selectById(id);
            Asserts.isTrue(Objects.nonNull(existing), SystemErrorCode.DATA_NOT_EXISTS, id);
            // 更新：直接更新
            entity.setUpdateTime(Moments.now());
            int success = scheduleTaskDao.update(entity);
            Asserts.greaterThan(success, 0, SystemErrorCode.UPDATE_DATA_ERROR, id);
        }

        return entity.getId();
    }

    @Override
    @Transactional
    public int delete(Long id) {
        // 本人校验：不存在或非本人一律 DATA_NOT_EXISTS
        ScheduleTaskPo existing = requireOwned(id);
        int rows = scheduleTaskDao.delete(id);
        // 已删除，按结束取消调度实例
        existing.setStatus(ScheduleTaskStatus.ENDED.name());
        scheduleTrigger.sync(existing);
        return rows;
    }

    @Override
    public List<ScheduleTaskVo> mine() {
        ScheduleTaskSelectDto select = new ScheduleTaskSelectDto();
        select.setUserId(PrincipalContextHolder.getUserId());
        select.setSorts(List.of("createTime,desc"));
        return selectList(select);
    }

    @Override
    @Transactional
    public Long create(ScheduleTaskFormDto form) {
        // 仅 USER 会话可建；访客等一律拒绝
        Asserts.isTrue(SessionType.USER.equals(PrincipalContextHolder.getSessionType()),
            RuntimeErrorCode.SCHEDULE_SESSION_UNSUPPORTED);
        int max = runtimeProperties.getSchedule().getMaxTasksPerUser();
        Asserts.isTrue(countActiveOrPaused() < max, RuntimeErrorCode.SCHEDULE_LIMIT_EXCEEDED, max);
        // 表单校验（时区、CRON/ONCE、间隔）并把互斥字段算好
        FormFields fields = validateForm(form);
        Asserts.isTrue(Objects.nonNull(agentProfiles.resolveProfile(form.getAgentId())),
            RuntimeErrorCode.SCHEDULE_AGENT_INVALID);

        Long organId = PrincipalContextHolder.getOrganId();
        Long userId = PrincipalContextHolder.getUserId();
        Long passportId = PrincipalContextHolder.getPassportId();
        Long applicationId = PrincipalContextHolder.getApplicationId();
        Asserts.isTrue(Objects.nonNull(organId) && Objects.nonNull(userId)
                && Objects.nonNull(passportId) && Objects.nonNull(applicationId),
            SystemErrorCode.UNAUTHENTICATED);

        ScheduleTaskPo entity = new ScheduleTaskPo();
        entity.setId(idGenerator.generateId());
        // 身份锚点只取当前上下文，不接受前端传入
        entity.setOrganId(organId);
        entity.setUserId(userId);
        entity.setPassportId(passportId);
        entity.setApplicationId(applicationId);
        entity.setAcceptLanguage(PrincipalContextHolder.getAcceptLanguage());
        entity.setAgentId(form.getAgentId());
        entity.setTaskName(form.getTaskName());
        entity.setPrompt(form.getPrompt());
        entity.setScheduleType(form.getScheduleType().name());
        entity.setCronExpr(fields.cronExpr());
        entity.setRunAt(fields.runAt());
        entity.setTimeZone(form.getTimeZone());
        entity.setStatus(ScheduleTaskStatus.ACTIVE.name());
        entity.setRunCount(0);
        LocalDateTime now = Moments.now();
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        int success = scheduleTaskDao.insert(entity);
        Asserts.greaterThan(success, 0, SystemErrorCode.CREATE_DATA_ERROR);
        // 业务表与调度实例同事务
        scheduleTrigger.sync(entity);
        return entity.getId();
    }

    @Override
    @Transactional
    public Long update(Long id, ScheduleTaskFormDto form) {
        ScheduleTaskPo existing = requireOwned(id);
        FormFields fields = validateForm(form);
        Asserts.isTrue(Objects.nonNull(agentProfiles.resolveProfile(form.getAgentId())),
            RuntimeErrorCode.SCHEDULE_AGENT_INVALID);

        ScheduleTaskPo definition = new ScheduleTaskPo();
        definition.setId(id);
        definition.setAgentId(form.getAgentId());
        definition.setTaskName(form.getTaskName());
        definition.setPrompt(form.getPrompt());
        definition.setScheduleType(form.getScheduleType().name());
        definition.setCronExpr(fields.cronExpr());
        definition.setRunAt(fields.runAt());
        definition.setTimeZone(form.getTimeZone());
        int success = scheduleTaskDao.updateDefinition(definition);
        Asserts.greaterThan(success, 0, SystemErrorCode.UPDATE_DATA_ERROR, id);
        // 改定义不改状态；仅启用中需要重排调度
        if (Objects.equals(existing.getStatus(), ScheduleTaskStatus.ACTIVE.name())) {
            ScheduleTaskPo latest = scheduleTaskDao.selectById(id);
            scheduleTrigger.sync(latest);
        }
        return id;
    }

    @Override
    @Transactional
    public int pause(Long id) {
        ScheduleTaskPo existing = requireOwned(id);
        Asserts.isTrue(Objects.equals(existing.getStatus(), ScheduleTaskStatus.ACTIVE.name()),
            SystemErrorCode.PARAM_VAL_INVALID, "status");
        int rows = scheduleTaskDao.updateStatus(id, ScheduleTaskStatus.PAUSED.name(), null);
        existing.setStatus(ScheduleTaskStatus.PAUSED.name());
        existing.setPauseReason(null);
        scheduleTrigger.sync(existing);
        return rows;
    }

    @Override
    @Transactional
    public int resume(Long id) {
        ScheduleTaskPo existing = requireOwned(id);
        String status = existing.getStatus();
        Asserts.isTrue(Objects.equals(status, ScheduleTaskStatus.PAUSED.name())
                || Objects.equals(status, ScheduleTaskStatus.ENDED.name()),
            SystemErrorCode.PARAM_VAL_INVALID, "status");
        // 已结束的仅一次：计划时间已过不能再恢复
        if (Objects.equals(existing.getScheduleType(), ScheduleType.ONCE.name())
            && Objects.isNull(ScheduleTrigger.nextFire(existing, Instant.now()))) {
            throw new BusinessException(SystemErrorCode.PARAM_VAL_INVALID, "runAt");
        }
        int rows = scheduleTaskDao.updateStatus(id, ScheduleTaskStatus.ACTIVE.name(), null);
        existing.setStatus(ScheduleTaskStatus.ACTIVE.name());
        existing.setPauseReason(null);
        scheduleTrigger.sync(existing);
        return rows;
    }

    @Override
    public int runNow(Long id) {
        ScheduleTaskPo existing = requireOwned(id);
        scheduleRunner.runNow(existing);
        return 1;
    }

    /**
     * 隔离查询本人任务；不存在或 user_id 不是当前用户 → {@link SystemErrorCode#DATA_NOT_EXISTS}。
     *
     * @param id 任务主键
     * @return 本人任务行
     */
    private ScheduleTaskPo requireOwned(Long id) {
        ScheduleTaskPo existing = scheduleTaskDao.selectById(id);
        Asserts.isTrue(Objects.nonNull(existing)
                && Objects.equals(existing.getUserId(), PrincipalContextHolder.getUserId()),
            SystemErrorCode.DATA_NOT_EXISTS, id);
        return existing;
    }

    /**
     * 本人 ACTIVE + PAUSED 任务数（ENDED 不计入上限）。
     *
     * @return 条数
     */
    private int countActiveOrPaused() {
        ScheduleTaskSelectDto select = new ScheduleTaskSelectDto();
        select.setUserId(PrincipalContextHolder.getUserId());
        int count = 0;
        List<ScheduleTaskPo> rows = scheduleTaskDao.selectList(select);
        for (ScheduleTaskPo row : rows) {
            String status = row.getStatus();
            if (Objects.equals(status, ScheduleTaskStatus.ACTIVE.name())
                || Objects.equals(status, ScheduleTaskStatus.PAUSED.name())) {
                count++;
            }
        }
        return count;
    }

    /**
     * 表单校验：时区、prompt 长度、CRON/ONCE 互斥与间隔；返回入库用的互斥字段。
     *
     * @param form 表单
     * @return 校验后的 cron / runAt（另一种为 null）
     */
    private FormFields validateForm(ScheduleTaskFormDto form) {
        ZoneId zone;
        try {
            zone = ZoneId.of(form.getTimeZone());
        } catch (DateTimeException ex) {
            throw new BusinessException(SystemErrorCode.PARAM_VAL_INVALID, "timeZone");
        }
        int inputMax = runtimeProperties.getState().getUserInputMaxChars();
        Asserts.isTrue(form.getPrompt().length() <= inputMax,
            SystemErrorCode.PARAM_EXCEEDS_SIZE, "prompt", inputMax);

        return switch (form.getScheduleType()) {
            case CRON -> {
                String cron = form.getCronExpr();
                Asserts.isTrue(Strings.isNotBlank(cron), SystemErrorCode.PARAM_REQUIRED, "cronExpr");
                Asserts.isTrue(CronExpression.isValidExpression(cron), SystemErrorCode.PARAM_VAL_INVALID, "cronExpr");
                ScheduleTrigger.requireInterval(cron, zone, runtimeProperties.getSchedule().getMinInterval());
                // CRON 不存 run_at
                yield new FormFields(cron, null);
            }
            case ONCE -> {
                LocalDateTime runAtLocal = form.getRunAt();
                Asserts.isTrue(Objects.nonNull(runAtLocal), SystemErrorCode.PARAM_REQUIRED, "runAt");
                // 用户在 timeZone 下选的本地时间，换算到服务端时区入库
                LocalDateTime runAtServer = ScheduleTrigger.toLocal(runAtLocal.atZone(zone).toInstant());
                Asserts.isTrue(runAtServer.isAfter(Moments.now()), SystemErrorCode.PARAM_VAL_INVALID, "runAt");
                // ONCE 不存 cron_expr
                yield new FormFields(null, runAtServer);
            }
        };
    }

    /**
     * 校验后的互斥调度字段。
     *
     * @param cronExpr CRON 表达式；ONCE 时为空
     * @param runAt    服务端时区的计划时间；CRON 时为空
     */
    private record FormFields(@Nullable String cronExpr, @Nullable LocalDateTime runAt) {

    }
}
