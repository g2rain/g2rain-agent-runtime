package com.g2rain.agent.runtime.engine.tools.capability;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityContext;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.basis.dto.FileImportDto;
import com.g2rain.basis.enums.FileSource;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.model.Result;
import com.g2rain.model.nexus.dto.ImageGenerationRequest;
import com.g2rain.model.nexus.vo.ImageGenerationResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 生成图片：每轮上限、url / b64_json 入库路径。
 *
 * @author alpha
 * @since 2026/12/17
 */
class MediaImageGenerateCapabilityTest {

    private FileObjectClient files;

    private ModelGateway gateway;

    private TurnMediaSupport media;

    private MediaImageGenerateCapability capability;

    private CapabilityContext context;

    private final List<Attachment> reply = new ArrayList<>();

    @BeforeEach
    void setUp() {
        files = mock(FileObjectClient.class);
        gateway = mock(ModelGateway.class);
        media = mock(TurnMediaSupport.class);
        capability = new MediaImageGenerateCapability(files, gateway, new RuntimeProperties(), media);
        context = mock(CapabilityContext.class);
        when(context.replyAttachments()).thenAnswer(_ -> List.copyOf(reply));
        org.mockito.Mockito.doAnswer(invocation -> {
            reply.add(invocation.getArgument(0));
            return null;
        }).when(context).attach(any());
    }

    @Test
    void call_url_importsAndAttaches() {
        when(gateway.generateImage(any())).thenReturn(responseUrl("https://cdn.example/a.png"));
        when(files.importFromUrl(any())).thenReturn(Result.success(file(101L, "generated.png")));

        CapabilityResult result = capability.call(new CapabilityCall(args("一只猫"), context));

        assertThat(result.ok()).isTrue();
        assertThat(result.content()).isEqualTo(ReactPrompt.MEDIA_IMAGE_GENERATED.formatted("101"));
        assertThat(reply).hasSize(1);
        assertThat(reply.getFirst().type()).isEqualTo(AttachmentType.IMAGE);
        assertThat(reply.getFirst().fileId()).isEqualTo(101L);
        ArgumentCaptor<FileImportDto> captor = ArgumentCaptor.forClass(FileImportDto.class);
        verify(files).importFromUrl(captor.capture());
        assertThat(captor.getValue().getUrl()).isEqualTo("https://cdn.example/a.png");
        assertThat(captor.getValue().getSource()).isEqualTo(FileSource.GENERATED.name());
        verify(files, never()).upload(any(), any(), any(), any(), any());
    }

    @Test
    void call_b64_uploadsGenerated() {
        String b64 = Base64.getEncoder().encodeToString(new byte[]{1, 2, 3});
        when(gateway.generateImage(any())).thenReturn(responseB64(b64));
        when(files.upload(any(), eq(FileSource.GENERATED.name()), isNull(), isNull(), isNull()))
            .thenReturn(Result.success(file(202L, "generated.png")));

        CapabilityResult result = capability.call(new CapabilityCall(args("一只狗"), context));

        assertThat(result.ok()).isTrue();
        assertThat(reply.getFirst().fileId()).isEqualTo(202L);
        ArgumentCaptor<MultipartFile> fileCaptor = ArgumentCaptor.forClass(MultipartFile.class);
        verify(files).upload(fileCaptor.capture(), eq(FileSource.GENERATED.name()), isNull(), isNull(), isNull());
        assertThat(fileCaptor.getValue().getSize()).isEqualTo(3L);
        verify(files, never()).importFromUrl(any());
    }

    @Test
    void call_atLimit_failsWithoutCallingNexus() {
        reply.add(new Attachment(AttachmentType.IMAGE, "a.png", "", 1L));
        reply.add(new Attachment(AttachmentType.IMAGE, "b.png", "", 2L));
        reply.add(new Attachment(AttachmentType.IMAGE, "c.png", "", 3L));
        reply.add(new Attachment(AttachmentType.IMAGE, "d.png", "", 4L));

        CapabilityResult result = capability.call(new CapabilityCall(args("再来一张"), context));

        assertThat(result.ok()).isFalse();
        verify(gateway, never()).generateImage(any());
    }

    @Test
    void call_passesSize() {
        when(gateway.generateImage(any())).thenReturn(responseUrl("https://cdn.example/a.png"));
        when(files.importFromUrl(any())).thenReturn(Result.success(file(1L, "generated.png")));
        ObjectNode args = args("风景");
        args.put("size", "1024x1024");

        capability.call(new CapabilityCall(args, context));

        ArgumentCaptor<ImageGenerationRequest> captor = ArgumentCaptor.forClass(ImageGenerationRequest.class);
        verify(gateway).generateImage(captor.capture());
        assertThat(captor.getValue().getSize()).isEqualTo("1024x1024");
        assertThat(captor.getValue().getModel()).isNull();
    }

    @Test
    void call_withImageFileIds_setsReferenceImages() {
        ObjectNode args = args("按参考图生成");
        ArrayNode ids = args.putArray("imageFileIds");
        ids.add(9L);
        ids.add(10L);
        when(media.referenceImages(ids, context))
            .thenReturn(List.of("data:image/png;base64,abc", "data:image/png;base64,def"));
        when(gateway.generateImage(any())).thenReturn(responseUrl("https://cdn.example/a.png"));
        when(files.importFromUrl(any())).thenReturn(Result.success(file(101L, "generated.png")));

        CapabilityResult result = capability.call(new CapabilityCall(args, context));

        assertThat(result.ok()).isTrue();
        ArgumentCaptor<ImageGenerationRequest> captor = ArgumentCaptor.forClass(ImageGenerationRequest.class);
        verify(gateway).generateImage(captor.capture());
        assertThat(captor.getValue().getImages())
            .containsExactly("data:image/png;base64,abc", "data:image/png;base64,def");
    }

    private static ObjectNode args(String prompt) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("prompt", prompt);
        return node;
    }

    private static ImageGenerationResponse responseUrl(String url) {
        ImageGenerationResponse response = new ImageGenerationResponse();
        ImageGenerationResponse.ImageData data = new ImageGenerationResponse.ImageData();
        data.setUrl(url);
        response.setData(List.of(data));
        return response;
    }

    private static ImageGenerationResponse responseB64(String b64) {
        ImageGenerationResponse response = new ImageGenerationResponse();
        ImageGenerationResponse.ImageData data = new ImageGenerationResponse.ImageData();
        data.setB64Json(b64);
        response.setData(List.of(data));
        return response;
    }

    private static FileObjectVo file(long id, String name) {
        FileObjectVo vo = new FileObjectVo();
        vo.setId(id);
        vo.setName(name);
        return vo;
    }
}
