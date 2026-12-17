package com.g2rain.agent.runtime.api;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.model.Result;
import com.g2rain.agent.runtime.dto.MediaGenerationSelectDto;
import com.g2rain.agent.runtime.vo.MediaGenerationVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;

import java.util.List;


/**
 * 异步媒体生成记录表API接口
 * 表名: media_generation
 *
 * @author G2rain Generator
 */
@Tag(name = "异步媒体生成记录表", description = "异步媒体生成记录表相关接口")
public interface MediaGenerationApi {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return 数据列表
     */
    @GetMapping("/list")
    @Operation(summary = "查询异步媒体生成记录表列表", description = "根据查询条件返回异步媒体生成记录表列表")
    Result<List<MediaGenerationVo>> selectList(MediaGenerationSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页数据
     */
    @GetMapping("/page")
    @Operation(summary = "分页查询异步媒体生成记录表列表", description = "分页查询异步媒体生成记录表列表")
    Result<PageData<MediaGenerationVo>> selectPage(PageSelectListDto<MediaGenerationSelectDto> selectDto);
}