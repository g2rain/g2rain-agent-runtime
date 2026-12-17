package com.g2rain.agent.runtime.service.impl;

import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.id.IdGenerator;
import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.utils.Asserts;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.validation.Validations;
import com.g2rain.agent.runtime.converter.MediaGenerationConverter;
import com.g2rain.agent.runtime.dao.MediaGenerationDao;
import com.g2rain.agent.runtime.dao.po.MediaGenerationPo;
import com.g2rain.agent.runtime.dto.MediaGenerationAddDto;
import com.g2rain.agent.runtime.dto.MediaGenerationDto;
import com.g2rain.agent.runtime.dto.MediaGenerationEditDto;
import com.g2rain.agent.runtime.dto.MediaGenerationSelectDto;
import com.g2rain.agent.runtime.service.MediaGenerationService;
import com.g2rain.agent.runtime.vo.MediaGenerationVo;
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
 * 异步媒体生成记录表服务实现类
 * 表名: media_generation
 *
 * @author G2rain Generator
 */
@Service(value = "mediaGenerationServiceImpl")
public class MediaGenerationServiceImpl implements MediaGenerationService {

    @Resource(name = "mediaGenerationDao")
    private MediaGenerationDao mediaGenerationDao;

    private IdGenerator idGenerator;

    @Qualifier("idGenerator")
    @Autowired(required = false)
    public void setIdGenerator(IdGenerator idGenerator) {
        this.idGenerator = idGenerator;
    }

    @Override
    public List<MediaGenerationVo> selectList(MediaGenerationSelectDto selectDto) {
        return mediaGenerationDao.selectList(selectDto)
            .stream()
            .map(MediaGenerationConverter.INSTANCE::po2vo)
            .toList();
    }

    @Override
    public PageData<MediaGenerationVo> selectPage(PageSelectListDto<MediaGenerationSelectDto> selectDto) {
        Page<MediaGenerationPo> page = PageContext.of(selectDto.getPageNum(), selectDto.getPageSize(), () ->
            mediaGenerationDao.selectList(selectDto.getQuery())
        );
        List<MediaGenerationVo> result = page.getResult()
            .stream()
            .map(MediaGenerationConverter.INSTANCE::po2vo)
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
    public Long add(MediaGenerationAddDto addDto) {
        return save(MediaGenerationConverter.INSTANCE.add2dto(addDto));
    }

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param editDto 修改入参
     * @return 修改记录的主键
     */
    @Override
    public Long edit(MediaGenerationEditDto editDto) {
        return save(MediaGenerationConverter.INSTANCE.edit2dto(editDto));
    }

    @Override
    public Long save(MediaGenerationDto dto) {
        Validations.validateSave(dto);

        // 转换 DTO 为 PO
        MediaGenerationPo entity = MediaGenerationConverter.INSTANCE.dto2po(dto);

        // 判断是新增还是更新
        Long id = entity.getId();
        if (Objects.isNull(id) || id == 0) {
            // 新增：使用IdGenerator生成主键
            entity.setId(idGenerator.generateId());
            LocalDateTime now = Moments.now();
            entity.setUpdateTime(now);
            entity.setCreateTime(now);
            int success = mediaGenerationDao.insert(entity);
            Asserts.greaterThan(success, 0, SystemErrorCode.CREATE_DATA_ERROR);
        } else {
            MediaGenerationPo existing = mediaGenerationDao.selectById(id);
            Asserts.isTrue(Objects.nonNull(existing), SystemErrorCode.DATA_NOT_EXISTS, id);
            // 更新：直接更新
            entity.setUpdateTime(Moments.now());
            int success = mediaGenerationDao.update(entity);
            Asserts.greaterThan(success, 0, SystemErrorCode.UPDATE_DATA_ERROR, id);
        }

        return entity.getId();
    }

    @Override
    public int delete(Long id) {
        MediaGenerationPo existing = mediaGenerationDao.selectById(id);
        Asserts.isTrue(Objects.nonNull(existing), SystemErrorCode.DATA_NOT_EXISTS, id);
        return mediaGenerationDao.delete(id);
    }
}