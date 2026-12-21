package com.g2rain.agent.runtime.engine.tools.capability;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dto.MediaGenerationAddDto;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.service.MediaGenerationService;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityContext;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import com.g2rain.model.nexus.dto.VideoGenerationRequest;
import com.g2rain.model.nexus.enums.VideoImageRole;
import com.g2rain.model.nexus.vo.VideoGenerationResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 生成视频：每轮上限、提交后附件带 generationId 与 GENERATING 状态。
 *
 * @author alpha
 * @since 2026/12/17
 */
class MediaVideoGenerateCapabilityTest {

    private ModelGateway gateway;

    private MediaGenerationService mediaGenerations;

    private TurnMediaSupport media;

    private MediaVideoGenerateCapability capability;

    private CapabilityContext context;

    private final List<Attachment> reply = new ArrayList<>();

    @BeforeEach
    void setUp() {
        gateway = mock(ModelGateway.class);
        mediaGenerations = mock(MediaGenerationService.class);
        media = mock(TurnMediaSupport.class);
        capability = new MediaVideoGenerateCapability(gateway, mediaGenerations, new RuntimeProperties(), media);
        context = mock(CapabilityContext.class);
        when(context.organId()).thenReturn(1L);
        when(context.userId()).thenReturn(2L);
        when(context.conversationId()).thenReturn("c1");
        when(context.replyAttachments()).thenAnswer(_ -> List.copyOf(reply));
        org.mockito.Mockito.doAnswer(invocation -> {
            reply.add(invocation.getArgument(0));
            return null;
        }).when(context).attach(any());
    }

    @Test
    void call_submitsAndAttachesGeneratingVideo() {
        when(gateway.submitVideo(any())).thenReturn(video("task-9"));
        when(mediaGenerations.add(any())).thenReturn(55L);

        AtomicReference<CapabilityResult> held = new AtomicReference<>();
        runWithTrace(() -> held.set(capability.call(new CapabilityCall(args("海边日落"), context))));

        CapabilityResult result = held.get();
        assertThat(result.ok()).isTrue();
        assertThat(result.content()).isEqualTo(ReactPrompt.MEDIA_VIDEO_SUBMITTED);
        assertThat(reply).hasSize(1);
        Attachment attachment = reply.getFirst();
        assertThat(attachment.type()).isEqualTo(AttachmentType.VIDEO);
        assertThat(attachment.generationId()).isEqualTo(55L);
        assertThat(attachment.fileId()).isNull();
        assertThat(attachment.status()).isEqualTo(AttachmentStatus.GENERATING);
        ArgumentCaptor<MediaGenerationAddDto> captor = ArgumentCaptor.forClass(MediaGenerationAddDto.class);
        verify(mediaGenerations).add(captor.capture());
        MediaGenerationAddDto add = captor.getValue();
        assertThat(add.getProviderTaskId()).isEqualTo("task-9");
        assertThat(add.getStatus()).isEqualTo(AttachmentStatus.GENERATING.name());
        assertThat(add.getTraceId()).isEqualTo("trace-1");
        assertThat(add.getDeadline()).isNotNull();
        ArgumentCaptor<VideoGenerationRequest> req = ArgumentCaptor.forClass(VideoGenerationRequest.class);
        verify(gateway).submitVideo(req.capture());
        assertThat(req.getValue().getModel()).isNull();
    }

    @Test
    void call_atLimit_failsWithoutSubmit() {
        reply.add(new Attachment(AttachmentType.VIDEO, "", "", null, 1L, null));

        AtomicReference<CapabilityResult> held = new AtomicReference<>();
        runWithTrace(() -> held.set(capability.call(new CapabilityCall(args("再来一条"), context))));

        assertThat(held.get().ok()).isFalse();
        verify(gateway, never()).submitVideo(any());
        verify(mediaGenerations, never()).add(any());
    }

    @Test
    void call_withReferenceImages_setsImagesAndRole() {
        ObjectNode args = args("按参考图生成视频");
        ArrayNode ids = args.putArray("imageFileIds");
        ids.add(9L);
        args.put("imageRole", VideoImageRole.REFERENCE.name());
        when(media.referenceImages(ids, context)).thenReturn(List.of("data:image/png;base64,abc"));
        when(gateway.submitVideo(any())).thenReturn(video("task-ref"));
        when(mediaGenerations.add(any())).thenReturn(66L);

        AtomicReference<CapabilityResult> held = new AtomicReference<>();
        runWithTrace(() -> held.set(capability.call(new CapabilityCall(args, context))));

        assertThat(held.get().ok()).isTrue();
        ArgumentCaptor<VideoGenerationRequest> req = ArgumentCaptor.forClass(VideoGenerationRequest.class);
        verify(gateway).submitVideo(req.capture());
        assertThat(req.getValue().getImages()).containsExactly("data:image/png;base64,abc");
        assertThat(req.getValue().getImageRole()).isEqualTo(VideoImageRole.REFERENCE);
    }

    @Test
    void call_firstFrame_setsSingleImage() {
        ObjectNode args = args("以该图为首帧");
        ArrayNode ids = args.putArray("imageFileIds");
        ids.add(9L);
        args.put("imageRole", VideoImageRole.FIRST_FRAME.name());
        when(media.referenceImages(ids, context)).thenReturn(List.of("data:image/png;base64,abc"));
        when(gateway.submitVideo(any())).thenReturn(video("task-ff"));
        when(mediaGenerations.add(any())).thenReturn(67L);

        AtomicReference<CapabilityResult> held = new AtomicReference<>();
        runWithTrace(() -> held.set(capability.call(new CapabilityCall(args, context))));

        assertThat(held.get().ok()).isTrue();
        ArgumentCaptor<VideoGenerationRequest> req = ArgumentCaptor.forClass(VideoGenerationRequest.class);
        verify(gateway).submitVideo(req.capture());
        assertThat(req.getValue().getImageRole()).isEqualTo(VideoImageRole.FIRST_FRAME);
        assertThat(req.getValue().getImages()).hasSize(1);
    }

    @Test
    void call_imageFileIdsWithoutRole_fails() {
        ObjectNode args = args("缺 role");
        args.putArray("imageFileIds").add(9L);

        AtomicReference<CapabilityResult> held = new AtomicReference<>();
        runWithTrace(() -> held.set(capability.call(new CapabilityCall(args, context))));

        assertThat(held.get().ok()).isFalse();
        assertThat(held.get().content()).contains("imageRole");
        verify(gateway, never()).submitVideo(any());
    }

    @Test
    void call_firstFrameWithTwoImages_fails() {
        ObjectNode args = args("首帧多张");
        ArrayNode ids = args.putArray("imageFileIds");
        ids.add(9L);
        ids.add(10L);
        args.put("imageRole", VideoImageRole.FIRST_FRAME.name());

        AtomicReference<CapabilityResult> held = new AtomicReference<>();
        runWithTrace(() -> held.set(capability.call(new CapabilityCall(args, context))));

        assertThat(held.get().ok()).isFalse();
        verify(gateway, never()).submitVideo(any());
    }

    private static void runWithTrace(Runnable action) {
        PrincipalContext principal = PrincipalContext.of();
        principal.setTraceId("trace-1");
        PrincipalContextHolder.runWith(principal, action);
    }

    private static ObjectNode args(String prompt) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("prompt", prompt);
        return node;
    }

    private static VideoGenerationResponse video(String id) {
        VideoGenerationResponse response = new VideoGenerationResponse();
        response.setId(id);
        response.setStatus("queued");
        return response;
    }
}
