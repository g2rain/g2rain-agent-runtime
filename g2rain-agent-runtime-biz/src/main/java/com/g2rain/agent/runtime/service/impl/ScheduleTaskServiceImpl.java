package com.g2rain.agent.runtime.service.impl;

import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.id.IdGenerator;
import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.utils.Asserts;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.validation.Validations;
import com.g2rain.agent.runtime.converter.ScheduleTaskConverter;
import com.g2rain.agent.runtime.dao.ScheduleTaskDao;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleTaskAddDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskEditDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskSelectDto;
import com.g2rain.agent.runtime.service.ScheduleTaskService;
import com.g2rain.agent.runtime.vo.ScheduleTaskVo;
import com.g2rain.mybatis.pagination.PageContext;
import com.g2rain.mybatis.pagination.model.Page;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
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
    public int delete(Long id) {
        ScheduleTaskPo existing = scheduleTaskDao.selectById(id);
        Asserts.isTrue(Objects.nonNull(existing), SystemErrorCode.DATA_NOT_EXISTS, id);
        return scheduleTaskDao.delete(id);
    }
}