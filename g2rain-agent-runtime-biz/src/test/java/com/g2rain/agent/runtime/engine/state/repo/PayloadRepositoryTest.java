package com.g2rain.agent.runtime.engine.state.repo;

import com.g2rain.agent.runtime.domain.state.task.PayloadType;
import com.g2rain.agent.runtime.dto.TaskNodePayloadDto;
import com.g2rain.agent.runtime.dto.TaskNodePayloadSelectDto;
import com.g2rain.agent.runtime.service.TaskNodePayloadService;
import com.g2rain.agent.runtime.vo.TaskNodePayloadVo;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link PayloadRepository} 证据报文与空间字段读写。
 *
 * @author alpha
 * @since 2026/12/10
 */
class PayloadRepositoryTest {

    private TaskNodePayloadService service;

    private PayloadRepository repository;

    @BeforeEach
    void setUp() {
        service = mock(TaskNodePayloadService.class);
        repository = new PayloadRepository(service);
    }

    @Test
    void saveArtifact_persistsArtifactRow() {
        PrincipalContextHolder.runWith(PrincipalContext.of(), () ->
            repository.saveArtifact("p1", "t1", "n1", "tool", "tr1", "{\"a\":1}"));

        ArgumentCaptor<TaskNodePayloadDto> captor = ArgumentCaptor.forClass(TaskNodePayloadDto.class);
        verify(service).save(captor.capture());
        TaskNodePayloadDto dto = captor.getValue();
        assertThat(dto.getPayloadId()).isEqualTo("p1");
        assertThat(dto.getTaskId()).isEqualTo("t1");
        assertThat(dto.getNodeId()).isEqualTo("n1");
        assertThat(dto.getPayloadType()).isEqualTo(PayloadType.ARTIFACT.name());
        assertThat(dto.getToolName()).isEqualTo("tool");
        assertThat(dto.getTraceId()).isEqualTo("tr1");
        assertThat(dto.getPayloadData()).isEqualTo("{\"a\":1}");
    }

    @Test
    void loadArtifact_returnsFirstPayloadOrNull() {
        TaskNodePayloadVo vo = new TaskNodePayloadVo();
        vo.setPayloadData("{\"x\":1}");
        when(service.selectList(any())).thenReturn(List.of(vo));

        assertThat(repository.loadArtifact("p1")).isEqualTo("{\"x\":1}");

        when(service.selectList(any())).thenReturn(List.of());
        assertThat(repository.loadArtifact("missing")).isNull();
    }

    @Test
    void saveSpaceField_persistsSpaceFieldRowWithFieldName() {
        PrincipalContextHolder.runWith(PrincipalContext.of(), () ->
            repository.saveSpaceField("p2", "t1", "n1", "outputs", "tr1", "{\"k\":1}"));

        ArgumentCaptor<TaskNodePayloadDto> captor = ArgumentCaptor.forClass(TaskNodePayloadDto.class);
        verify(service).save(captor.capture());
        TaskNodePayloadDto dto = captor.getValue();
        assertThat(dto.getPayloadType()).isEqualTo(PayloadType.SPACE_FIELD.name());
        assertThat(dto.getFieldName()).isEqualTo("outputs");
        assertThat(dto.getToolName()).isNull();
        assertThat(dto.getPayloadData()).isEqualTo("{\"k\":1}");
    }

    @Test
    void loadSpaceField_queriesSpaceFieldType() {
        when(service.selectList(any())).thenReturn(List.of());

        assertThat(repository.loadSpaceField("p2")).isNull();

        ArgumentCaptor<TaskNodePayloadSelectDto> captor = ArgumentCaptor.forClass(TaskNodePayloadSelectDto.class);
        verify(service).selectList(captor.capture());
        assertThat(captor.getValue().getPayloadId()).isEqualTo("p2");
        assertThat(captor.getValue().getPayloadType()).isEqualTo(PayloadType.SPACE_FIELD.name());
    }
}
