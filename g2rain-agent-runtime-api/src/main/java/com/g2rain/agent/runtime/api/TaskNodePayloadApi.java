package com.g2rain.agent.runtime.api;

import com.g2rain.common.model.PageData;
import com.g2rain.common.model.PageSelectListDto;
import com.g2rain.common.model.Result;
import com.g2rain.agent.runtime.dto.TaskNodePayloadSelectDto;
import com.g2rain.agent.runtime.vo.TaskNodePayloadVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.service.annotation.GetExchange;


/**
 * 大报文溢出表API接口
 * 表名: task_node_payload
 *
 * @author G2rain Generator
 */
@Tag(name = "大报文溢出表", description = "大报文溢出表相关接口")
public interface TaskNodePayloadApi {

    /**
     * 根据条件查询列表
     *
     * @param selectDto 查询条件 DTO
     * @return 数据列表
     */
    @GetExchange("/list")
    @Operation(summary = "查询大报文溢出表列表", description = "根据查询条件返回大报文溢出表列表")
    Result<List<TaskNodePayloadVo>> selectList(TaskNodePayloadSelectDto selectDto);

    /**
     * 根据条件分页查询
     *
     * @param selectDto 查询条件DTO（包含分页参数）
     * @return 分页数据
     */
    @GetExchange("/page")
    @Operation(summary = "分页查询大报文溢出表列表", description = "分页查询大报文溢出表列表")
    Result<PageData<TaskNodePayloadVo>> selectPage(PageSelectListDto<TaskNodePayloadSelectDto> selectDto);
}