package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.MediaGenerationDao;
import com.g2rain.agent.runtime.dao.po.MediaGenerationPo;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.basis.dto.FileImportDto;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.model.Result;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import com.g2rain.model.nexus.vo.VideoGenerationResponse;
import com.g2rain.mybatis.pagination.PageContext;
import com.g2rain.mybatis.pagination.model.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 媒体生成轮询：完成入库、失败与超时。
 *
 * @author alpha
 * @since 2026/12/17
 */
class MediaGenerationPollRunnerTest {

    private MediaGenerationDao dao;

    private ModelGateway gateway;

    private FileObjectClient files;

    private OwnerContextResolver owners;

    private MediaGenerationPollRunner runner;

    @BeforeEach
    void setUp() {
        dao = mock(MediaGenerationDao.class);
        gateway = mock(ModelGateway.class);
        files = mock(FileObjectClient.class);
        owners = mock(OwnerContextResolver.class);
        when(owners.resolve(any(), any(), anyString())).thenReturn(PrincipalContext.of());
        runner = new MediaGenerationPollRunner(dao, gateway, files, owners, new RuntimeProperties());
    }

    @Test
    void poll_completed_importsAndMarksReady() {
        MediaGenerationPo row = generating(10L, "task-1", Moments.now().plusMinutes(10));
        VideoGenerationResponse response = new VideoGenerationResponse();
        response.setStatus("completed");
        response.setUrl("https://cdn.example/v.mp4");
        when(gateway.queryVideo("task-1")).thenReturn(response);
        FileObjectVo file = new FileObjectVo();
        file.setId(900L);
        when(files.importFromUrl(any())).thenReturn(Result.success(file));

        runPoll(List.of(row));

        ArgumentCaptor<MediaGenerationPo> captor = ArgumentCaptor.forClass(MediaGenerationPo.class);
        verify(dao).updateWithoutIsolation(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(AttachmentStatus.READY.name());
        assertThat(captor.getValue().getFileId()).isEqualTo(900L);
        ArgumentCaptor<FileImportDto> importCaptor = ArgumentCaptor.forClass(FileImportDto.class);
        verify(files).importFromUrl(importCaptor.capture());
        assertThat(importCaptor.getValue().getUrl()).isEqualTo("https://cdn.example/v.mp4");
    }

    @Test
    void poll_failed_marksFailed() {
        MediaGenerationPo row = generating(11L, "task-2", Moments.now().plusMinutes(10));
        VideoGenerationResponse response = new VideoGenerationResponse();
        response.setStatus("failed");
        when(gateway.queryVideo("task-2")).thenReturn(response);

        runPoll(List.of(row));

        ArgumentCaptor<MediaGenerationPo> captor = ArgumentCaptor.forClass(MediaGenerationPo.class);
        verify(dao).updateWithoutIsolation(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(AttachmentStatus.FAILED.name());
        assertThat(captor.getValue().getErrorCode()).isEqualTo(RuntimeErrorCode.MEDIA_GENERATION_FAILED.code());
        verify(files, never()).importFromUrl(any());
    }

    @Test
    void poll_pastDeadline_marksTimeoutWithoutQuery() {
        MediaGenerationPo row = generating(12L, "task-3", Moments.now().minusMinutes(1));

        runPoll(List.of(row));

        ArgumentCaptor<MediaGenerationPo> captor = ArgumentCaptor.forClass(MediaGenerationPo.class);
        verify(dao).updateWithoutIsolation(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(AttachmentStatus.FAILED.name());
        assertThat(captor.getValue().getErrorCode()).isEqualTo(RuntimeErrorCode.MEDIA_GENERATION_TIMEOUT.code());
        verify(gateway, never()).queryVideo(any());
    }

    @Test
    void poll_importFailed_keepsGenerating() {
        MediaGenerationPo row = generating(13L, "task-4", Moments.now().plusMinutes(10));
        VideoGenerationResponse response = new VideoGenerationResponse();
        response.setStatus("completed");
        response.setUrl("https://cdn.example/v.mp4");
        when(gateway.queryVideo("task-4")).thenReturn(response);
        when(files.importFromUrl(any())).thenReturn(
            Result.error(com.g2rain.common.exception.ErrorKind.UNAVAILABLE, "import-down", "import failed"));

        runPoll(List.of(row));

        verify(dao, never()).updateWithoutIsolation(any());
    }

    @Test
    void poll_importThrows_keepsGenerating() {
        MediaGenerationPo row = generating(14L, "task-5", Moments.now().plusMinutes(10));
        VideoGenerationResponse response = new VideoGenerationResponse();
        response.setStatus("completed");
        response.setUrl("https://cdn.example/v.mp4");
        when(gateway.queryVideo("task-5")).thenReturn(response);
        when(files.importFromUrl(any())).thenThrow(new RuntimeException("import boom"));

        runPoll(List.of(row));

        verify(dao, never()).updateWithoutIsolation(any());
    }

    @Test
    void poll_completedWithoutUrl_marksFailed() {
        MediaGenerationPo row = generating(15L, "task-6", Moments.now().plusMinutes(10));
        VideoGenerationResponse response = new VideoGenerationResponse();
        response.setStatus("completed");
        response.setUrl("  ");
        when(gateway.queryVideo("task-6")).thenReturn(response);

        runPoll(List.of(row));

        ArgumentCaptor<MediaGenerationPo> captor = ArgumentCaptor.forClass(MediaGenerationPo.class);
        verify(dao).updateWithoutIsolation(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(AttachmentStatus.FAILED.name());
        assertThat(captor.getValue().getErrorCode()).isEqualTo(RuntimeErrorCode.MEDIA_GENERATION_FAILED.code());
        verify(files, never()).importFromUrl(any());
    }

    private void runPoll(List<MediaGenerationPo> rows) {
        when(dao.selectListWithoutIsolation(any())).thenReturn(rows);
        try (MockedStatic<PageContext> pageContext = mockStatic(PageContext.class);
             MockedStatic<PrincipalContextHolder> holder = mockStatic(PrincipalContextHolder.class)) {
            pageContext.when(() -> PageContext.of(anyInt(), anyInt(), anyBoolean(), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    Runnable callback = invocation.getArgument(3);
                    callback.run();
                    @SuppressWarnings("unchecked")
                    Page<MediaGenerationPo> page = mock(Page.class);
                    when(page.getResult()).thenReturn(rows);
                    return page;
                });
            holder.when(() -> PrincipalContextHolder.runWith(any(PrincipalContext.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    Runnable runnable = invocation.getArgument(1);
                    runnable.run();
                    return null;
                });
            runner.poll();
        }
    }

    private static MediaGenerationPo generating(long id, String providerTaskId, LocalDateTime deadline) {
        MediaGenerationPo po = new MediaGenerationPo();
        po.setId(id);
        po.setOrganId(1L);
        po.setUserId(2L);
        po.setTraceId("trace-1");
        po.setProviderTaskId(providerTaskId);
        po.setStatus(AttachmentStatus.GENERATING.name());
        po.setDeadline(deadline);
        return po;
    }
}
