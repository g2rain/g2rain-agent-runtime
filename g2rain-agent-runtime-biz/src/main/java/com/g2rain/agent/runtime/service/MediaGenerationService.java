package com.g2rain.agent.runtime.service;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.agent.runtime.dto.MediaGenerationAddDto;
import com.g2rain.agent.runtime.dto.MediaGenerationDto;
import com.g2rain.agent.runtime.dto.MediaGenerationEditDto;
import com.g2rain.agent.runtime.dto.MediaGenerationSelectDto;
import com.g2rain.agent.runtime.vo.MediaGenerationVo;

import java.util.List;

/**
 * 异步媒体生成记录表服务接口
 * 表名: media_generation
 *
 * @author G2rain Generator
 */
public interface MediaGenerationService {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return VO 对象列表
     */
    List<MediaGenerationVo> selectList(MediaGenerationSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页 VO 数据
     */
    PageData<MediaGenerationVo> selectPage(PageSelectListDto<MediaGenerationSelectDto> selectDto);

    /**
     * 新增或更新数据
     *
     * @param dto 数据传输对象
     * @return 操作结果（影响行数）
     */
    Long save(MediaGenerationDto dto);

    /**
     * 新增数据。
     *
     * @param addDto 新增入参
     * @return 新增记录的主键
     */
    Long add(MediaGenerationAddDto addDto);

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param editDto 修改入参
     * @return 修改记录的主键
     */
    Long edit(MediaGenerationEditDto editDto);

    /**
     * 根据 ID 删除数据
     *
     * @param id 主键 ID
     * @return 操作结果（影响行数）
     */
    int delete(Long id);
}