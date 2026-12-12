package com.g2rain.agent.runtime.converter;

import com.g2rain.common.converter.CommonConverter;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.dto.ScheduleTaskAddDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskDto;
import com.g2rain.agent.runtime.dto.ScheduleTaskEditDto;
import com.g2rain.agent.runtime.vo.ScheduleTaskVo;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.factory.Mappers;

import java.time.LocalDateTime;

/**
 * 定时任务表转换器
 * 用于Po、Vo、Dto之间的相互转换
 * 表名: schedule_task
 *
 * @author G2rain Generator
 */
@Mapper(uses = CommonConverter.class)
public interface ScheduleTaskConverter {

    /**
     * 单例实例，通过 {@link Mappers#getMapper(Class)} 获取 MapStruct 自动生成的实现。
     */
    ScheduleTaskConverter INSTANCE = Mappers.getMapper(ScheduleTaskConverter.class);

    /**
     * Po -> Vo
     * 自动将 createTime 和 updateTime 从 {@link LocalDateTime} 转换为 {@link String}
     */
    @Mapping(target = "id", source = "id")
    @Mapping(target = "createTime", source = "createTime", qualifiedByName = "localDateTimeToString")
    @Mapping(target = "updateTime", source = "updateTime", qualifiedByName = "localDateTimeToString")
    ScheduleTaskVo po2vo(ScheduleTaskPo po);

    /**
     * Dto -> Po
     * 自动将 createTime 和 updateTime 从 {@link String} 转换为 {@link LocalDateTime}
     * 忽略 version 字段
     * 忽略 deleteFlag 字段
     */
    @Mapping(target = "version", ignore = true)
    @Mapping(target = "deleteFlag", ignore = true)
    @Mapping(target = "id", source = "id")
    @Mapping(target = "createTime", source = "createTime", qualifiedByName = "stringToLocalDateTime")
    @Mapping(target = "updateTime", source = "updateTime", qualifiedByName = "stringToLocalDateTime")
    ScheduleTaskPo dto2po(ScheduleTaskDto dto);

    /**
     * 新增入参转为统一保存 DTO。
     *
     * @param addDto 新增入参
     * @return 保存 DTO
     */
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    ScheduleTaskDto add2dto(ScheduleTaskAddDto addDto);

    /**
     * 修改入参转为统一保存 DTO。
     *
     * @param editDto 修改入参
     * @return 保存 DTO
     */
    @Mapping(target = "id", source = "id")
    @Mapping(target = "createTime", ignore = true)
    @Mapping(target = "updateTime", ignore = true)
    ScheduleTaskDto edit2dto(ScheduleTaskEditDto editDto);
}
