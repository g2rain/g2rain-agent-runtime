package com.g2rain.agent.runtime.service.impl;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.converter.ScheduleRunConverter;
import com.g2rain.agent.runtime.dao.ScheduleRunDao;
import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleRunPo;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleRunAddDto;
import com.g2rain.agent.runtime.dto.ScheduleRunDto;
import com.g2rain.agent.runtime.dto.ScheduleRunEditDto;
import com.g2rain.agent.runtime.dto.ScheduleRunSelectDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskSelectDto;
import com.g2rain.agent.runtime.service.ScheduleRunService;
import com.g2rain.agent.runtime.vo.ScheduleRunVo;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.id.IdGenerator;
import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.utils.Asserts;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.validation.Validations;
import com.g2rain.common.web.PrincipalContextHolder;
import com.g2rain.mybatis.pagination.PageContext;
import com.g2rain.mybatis.pagination.model.Page;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 定时任务执行记录表服务实现类
 * 表名: schedule_run
 *
 * @author G2rain Generator
 */
@Service(value = "scheduleRunServiceImpl")
public class ScheduleRunServiceImpl implements ScheduleRunService {

    @Resource(name = "scheduleRunDao")
    private ScheduleRunDao scheduleRunDao;

    @Resource(name = "scheduleTaskDao")
    private ScheduleTaskDao scheduleTaskDao;

    @Resource
    private RuntimeProperties runtimeProperties;

    private IdGenerator idGenerator;

    @Qualifier("idGenerator")
    @Autowired(required = false)
    public void setIdGenerator(IdGenerator idGenerator) {
        this.idGenerator = idGenerator;
    }

    @Override
    public List<ScheduleRunVo> selectList(ScheduleRunSelectDto selectDto) {
        return scheduleRunDao.selectList(selectDto)
            .stream()
            .map(ScheduleRunConverter.INSTANCE::po2vo)
            .toList();
    }

    @Override
    public PageData<ScheduleRunVo> selectPage(PageSelectListDto<ScheduleRunSelectDto> selectDto) {
        Page<ScheduleRunPo> page = PageContext.of(selectDto.getPageNum(), selectDto.getPageSize(), () ->
            scheduleRunDao.selectList(selectDto.getQuery())
        );
        List<ScheduleRunVo> result = page.getResult()
            .stream()
            .map(ScheduleRunConverter.INSTANCE::po2vo)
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
    public Long add(ScheduleRunAddDto addDto) {
        return save(ScheduleRunConverter.INSTANCE.add2dto(addDto));
    }

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param editDto 修改入参
     * @return 修改记录的主键
     */
    @Override
    public Long edit(ScheduleRunEditDto editDto) {
        return save(ScheduleRunConverter.INSTANCE.edit2dto(editDto));
    }

    @Override
    public Long save(ScheduleRunDto dto) {
        Validations.validateSave(dto);

        // 转换 DTO 为 PO
        ScheduleRunPo entity = ScheduleRunConverter.INSTANCE.dto2po(dto);

        // 判断是新增还是更新
        Long id = entity.getId();
        if (Objects.isNull(id) || id == 0) {
            // 新增：使用IdGenerator生成主键
            entity.setId(idGenerator.generateId());
            LocalDateTime now = Moments.now();
            entity.setUpdateTime(now);
            entity.setCreateTime(now);
            int success = scheduleRunDao.insert(entity);
            Asserts.greaterThan(success, 0, SystemErrorCode.CREATE_DATA_ERROR);
        } else {
            ScheduleRunPo existing = scheduleRunDao.selectById(id);
            Asserts.isTrue(Objects.nonNull(existing), SystemErrorCode.DATA_NOT_EXISTS, id);
            // 更新：直接更新
            entity.setUpdateTime(Moments.now());
            int success = scheduleRunDao.update(entity);
            Asserts.greaterThan(success, 0, SystemErrorCode.UPDATE_DATA_ERROR, id);
        }

        return entity.getId();
    }

    @Override
    public int delete(Long id) {
        ScheduleRunPo existing = scheduleRunDao.selectById(id);
        Asserts.isTrue(Objects.nonNull(existing), SystemErrorCode.DATA_NOT_EXISTS, id);
        return scheduleRunDao.delete(id);
    }

    @Override
    public PageData<ScheduleRunVo> mine(PageSelectListDto<ScheduleRunSelectDto> selectDto) {
        ScheduleRunSelectDto query = selectDto.getQuery();
        Asserts.isTrue(Objects.nonNull(query) && Objects.nonNull(query.getTaskId()),
            SystemErrorCode.PARAM_REQUIRED, "taskId");
        // 先校验所属任务是本人的，再分页
        requireOwnedTask(query.getTaskId());
        Page<ScheduleRunPo> page = PageContext.of(selectDto.getPageNum(), selectDto.getPageSize(), () ->
            scheduleRunDao.selectByTask(query.getTaskId())
        );
        List<ScheduleRunVo> result = page.getResult()
            .stream()
            .map(ScheduleRunConverter.INSTANCE::po2vo)
            .toList();
        return PageData.of(page.getPageNum(), page.getPageSize(), page.getTotal(), result);
    }

    @Override
    public List<ScheduleRunVo> unread() {
        List<Long> taskIds = currentTaskIds();
        if (Collections.isEmpty(taskIds)) {
            return List.of();
        }
        int limit = runtimeProperties.getSchedule().getUnreadMax();
        return scheduleRunDao.selectUnread(taskIds, limit)
            .stream()
            .map(ScheduleRunConverter.INSTANCE::po2vo)
            .toList();
    }

    @Override
    @Transactional
    public int read(Long id) {
        ScheduleRunPo existing = scheduleRunDao.selectById(id);
        Asserts.isTrue(Objects.nonNull(existing), SystemErrorCode.DATA_NOT_EXISTS, id);
        // 归属跟任务走：任务非本人则当作记录不存在
        requireOwnedTask(existing.getTaskId());
        ScheduleRunPo update = new ScheduleRunPo();
        update.setId(id);
        update.setReadFlag((byte) 1);
        update.setUpdateTime(Moments.now());
        int success = scheduleRunDao.update(update);
        Asserts.greaterThan(success, 0, SystemErrorCode.UPDATE_DATA_ERROR, id);
        return success;
    }

    /**
     * 隔离查询任务；不存在或非本人 → {@link SystemErrorCode#DATA_NOT_EXISTS}。
     *
     * @param taskId 任务主键
     */
    private void requireOwnedTask(Long taskId) {
        ScheduleTaskPo task = scheduleTaskDao.selectById(taskId);
        Asserts.isTrue(Objects.nonNull(task)
                && Objects.equals(task.getUserId(), PrincipalContextHolder.getUserId()),
            SystemErrorCode.DATA_NOT_EXISTS, taskId);
    }

    /**
     * 当前用户全部任务主键。
     *
     * @return 任务 ID 列表；没有任务时为空列表
     */
    private List<Long> currentTaskIds() {
        ScheduleTaskSelectDto select = new ScheduleTaskSelectDto();
        select.setUserId(PrincipalContextHolder.getUserId());
        List<ScheduleTaskPo> tasks = scheduleTaskDao.selectList(select);
        List<Long> ids = new ArrayList<>(tasks.size());
        for (ScheduleTaskPo task : tasks) {
            ids.add(task.getId());
        }
        return ids;
    }
}
