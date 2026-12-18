package com.g2rain.agent.runtime.engine.tools.capability;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityContext;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.model.Result;
import com.g2rain.model.nexus.enums.ModelCapability;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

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
 * 看图提问：会话内文件带 vision 头，会话外直接失败。
 *
 * @author alpha
 * @since 2026/12/17
 */
class MediaVisionAskCapabilityTest {

    private FileObjectClient files;

    private ModelGateway gateway;

    private MediaVisionAskCapability capability;

    private CapabilityContext context;

    @BeforeEach
    void setUp() {
        files = mock(FileObjectClient.class);
        gateway = mock(ModelGateway.class);
        TurnMediaSupport media = new TurnMediaSupport(files, gateway, new RuntimeProperties(),
            mock(RuntimeStateFacade.class), mock(com.g2rain.agent.runtime.service.MediaGenerationService.class));
        capability = new MediaVisionAskCapability(files, gateway, media);
        context = mock(CapabilityContext.class);
        when(context.organId()).thenReturn(1L);
    }

    /**
     * 会话里的图片：声明 vision，返回模型正文。
     */
    @Test
    void call_imageInConversation_requiresVision() {
        when(context.conversationContainsFile(9L)).thenReturn(true);
        when(files.selectByIds(List.of(9L))).thenReturn(Result.success(List.of(image())));
        when(files.content(9L)).thenReturn(ResponseEntity.ok(new ByteArrayResource(new byte[]{1, 2, 3})));
        when(gateway.chat(eq(ModelUse.MEDIA_ASK), isNull(), any(), isNull(), eq(List.of(ModelCapability.VISION))))
            .thenReturn(reply("画面里是一只猫"));

        CapabilityResult result = capability.call(new CapabilityCall(args(9L, "图里有什么"), context));

        assertThat(result.ok()).isTrue();
        assertThat(result.content()).isEqualTo("画面里是一只猫");
        verify(gateway).chat(eq(ModelUse.MEDIA_ASK), isNull(), any(), isNull(), eq(List.of(ModelCapability.VISION)));
    }

    /**
     * 文件没在本会话出现过：不读文件、不问模型。
     */
    @Test
    void call_fileOutsideConversation_fails() {
        when(context.conversationContainsFile(9L)).thenReturn(false);

        CapabilityResult result = capability.call(new CapabilityCall(args(9L, "图里有什么"), context));

        assertThat(result.ok()).isFalse();
        verify(files, never()).selectByIds(any());
        verify(gateway, never()).chat(any(), any(), any(), any(), any());
    }

    private static ObjectNode args(long fileId, String question) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("fileId", fileId);
        node.put("question", question);
        return node;
    }

    private static FileObjectVo image() {
        FileObjectVo file = new FileObjectVo();
        file.setId(9L);
        file.setOrganId(1L);
        file.setName("a.png");
        file.setContentType("image/png");
        file.setSize(10L);
        return file;
    }

    private static ChatCompletionResponse reply(String text) {
        ChatMessage message = new ChatMessage();
        message.setContent(text);
        ChatCompletionChoice choice = new ChatCompletionChoice();
        choice.setMessage(message);
        ChatCompletionResponse response = new ChatCompletionResponse();
        response.setChoices(List.of(choice));
        return response;
    }
}
