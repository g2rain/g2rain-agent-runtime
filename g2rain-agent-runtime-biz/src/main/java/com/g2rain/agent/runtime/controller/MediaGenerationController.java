package com.g2rain.agent.runtime.controller;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.model.Result;
import com.g2rain.agent.runtime.api.MediaGenerationApi;
import com.g2rain.agent.runtime.dto.MediaGenerationAddDto;
import com.g2rain.agent.runtime.dto.MediaGenerationDto;
import com.g2rain.agent.runtime.dto.MediaGenerationEditDto;
import com.g2rain.agent.runtime.dto.MediaGenerationSelectDto;
import com.g2rain.agent.runtime.service.MediaGenerationService;
import com.g2rain.agent.runtime.vo.MediaGenerationVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.annotation.Resource;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 异步媒体生成记录表控制器
 * 表名: media_generation
 *
 * @author G2rain Generator
 */
@RestController
@RequestMapping("/media_generation")
public class MediaGenerationController implements MediaGenerationApi {

    @Resource(name = "mediaGenerationServiceImpl")
    private MediaGenerationService mediaGenerationService;

    @Override
    public Result<List<MediaGenerationVo>> selectList(MediaGenerationSelectDto selectDto) {
        return Result.success(mediaGenerationService.selectList(selectDto));
    }

    @Override
    public Result<PageData<MediaGenerationVo>> selectPage(PageSelectListDto<MediaGenerationSelectDto> selectDto) {
        return Result.successPage(mediaGenerationService.selectPage(selectDto));
    }

    @PostMapping("/save")
    @Operation(summary = "新增或更新异步媒体生成记录表信息", description = "新增或更新异步媒体生成记录表基础信息")
    public Result<Long> save(@RequestBody MediaGenerationDto dto) {
        return Result.success(mediaGenerationService.save(dto));
    }

    /**
     * 新增数据。
     *
     * @param dto 新增入参
     * @return 新增记录的主键
     */
    @PostMapping("/add")
    @Operation(summary = "新增异步媒体生成记录表", description = "新增异步媒体生成记录表，必填字段在请求参数中单独标记")
    public Result<Long> add(@RequestBody @Validated MediaGenerationAddDto dto) {
        return Result.success(mediaGenerationService.add(dto));
    }

    /**
     * 修改数据；只传要修改的字段，未传的字段不修改。
     *
     * @param dto 修改入参
     * @return 修改记录的主键
     */
    @PostMapping("/edit")
    @Operation(summary = "修改异步媒体生成记录表", description = "修改异步媒体生成记录表：只传要修改的字段，未传的字段不修改")
    public Result<Long> edit(@RequestBody @Validated MediaGenerationEditDto dto) {
        return Result.success(mediaGenerationService.edit(dto));
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "删除异步媒体生成记录表记录", description = "根据主键删除异步媒体生成记录表记录")
    public Result<Integer> delete(@Parameter(description = "异步媒体生成记录表标识") @PathVariable Long id) {
        return Result.success(mediaGenerationService.delete(id));
    }
}