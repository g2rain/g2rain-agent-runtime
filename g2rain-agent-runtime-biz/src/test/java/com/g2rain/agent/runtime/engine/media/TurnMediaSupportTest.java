package com.g2rain.agent.runtime.engine.media;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.service.MediaGenerationService;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.vo.ChatMessageVo;
import com.g2rain.agent.runtime.vo.MediaGenerationVo;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.model.Result;
import com.g2rain.model.nexus.enums.ModelCapability;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 用户附件校验、描述复用与本轮 data URL 只取一次。
 *
 * @author alpha
 * @since 2026/12/17
 */
class TurnMediaSupportTest {

    private FileObjectClient files;

    private ModelGateway gateway;

    private RuntimeStateFacade stateFacade;

    private MediaGenerationService mediaGenerations;

    private TurnMediaSupport support;

    private DefaultTurnScope turn;

    @BeforeEach
    void setUp() {
        files = mock(FileObjectClient.class);
        gateway = mock(ModelGateway.class);
        stateFacade = mock(RuntimeStateFacade.class);
        mediaGenerations = mock(MediaGenerationService.class);
        support = new TurnMediaSupport(files, gateway, new RuntimeProperties(), stateFacade, mediaGenerations);
        turn = scope();
    }

    /**
     * 按 generationId 一次批量回填 status 与 fileId。
     */
    @Test
    void hydrateGenerationFields_fillsStatusAndFileId() {
        ChatMessageVo message = new ChatMessageVo();
        message.setAttachments(List.of(new Attachment(AttachmentType.VIDEO, "", "", null, 55L, null)));
        MediaGenerationVo row = new MediaGenerationVo();
        row.setId(55L);
        row.setStatus(AttachmentStatus.READY.name());
        row.setFileId(900L);
        when(mediaGenerations.selectList(any())).thenReturn(List.of(row));

        support.hydrateGenerationFields(List.of(message), ChatMessageVo::getAttachments, ChatMessageVo::setAttachments);

        Attachment hydrated = message.getAttachments().getFirst();
        assertThat(hydrated.status()).isEqualTo(AttachmentStatus.READY);
        assertThat(hydrated.fileId()).isEqualTo(900L);
        assertThat(hydrated.generationId()).isEqualTo(55L);
    }

    /**
     * 缺失、类型不对、超限、机构不符、超过条数都是附件无效。
     */
    @Test
    void bind_invalidFile_rejects() {
        appendUser("看一下");

        assertInvalid(List.of(9L), Result.success(List.of()));
        assertInvalid(List.of(9L), Result.success(List.of(file(9L, 1L, "a.txt", "text/plain", 10L))));
        long oversize = new RuntimeProperties().getMedia().getMaxImageSize().toBytes() + 1;
        assertInvalid(List.of(9L), Result.success(List.of(file(9L, 1L, "a.png", "image/png", oversize))));
        assertInvalid(List.of(9L), Result.success(List.of(file(9L, 99L, "a.png", "image/png", 10L))));

        TurnRequest tooMany = request(List.of(1L, 2L, 3L, 4L, 5L));
        assertThatThrownBy(() -> support.bindUserAttachments(tooMany, turn))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.ATTACHMENT_INVALID.code());
        verify(files, never()).selectByIds(List.of(1L, 2L, 3L, 4L, 5L));
    }

    /**
     * 合法图片挂到本轮用户消息，描述先留空。
     */
    @Test
    void bind_image_attachesEmptyContent() {
        DialogueMessage user = appendUser("看一下");
        when(files.selectByIds(List.of(9L))).thenReturn(Result.success(List.of(
            file(9L, 1L, "a.png", "image/png", 10L))));

        support.bindUserAttachments(request(List.of(9L)), turn);

        Attachment attachment = user.getAttachments().getFirst();
        assertThat(attachment.type()).isEqualTo(AttachmentType.IMAGE);
        assertThat(attachment.title()).isEqualTo("a.png");
        assertThat(attachment.content()).isEmpty();
        assertThat(attachment.fileId()).isEqualTo(9L);
    }

    /**
     * 本条已有描述则跳过；上一轮同一文件的描述直接抄过来，不再调模型。
     */
    @Test
    void describe_reusesPriorAndSkipsFilled() {
        DialogueMessage prior = DialogueMessage.userText("上次", "old-trace");
        prior.setAttachments(List.of(new Attachment(AttachmentType.IMAGE, "a.png", "一只猫", 9L)));
        turn.append(prior);
        DialogueMessage current = appendUser("再看");
        current.setAttachments(List.of(new Attachment(AttachmentType.IMAGE, "a.png", "", 9L)));

        support.describeNewAttachments(context("再看"));

        assertThat(current.getAttachments().getFirst().content()).isEqualTo("一只猫");
        verify(gateway, never()).chat(any(), any(), any(), any(), any());
        verify(stateFacade).flush(turn);

        current.setAttachments(List.of(new Attachment(AttachmentType.IMAGE, "a.png", "一只猫", 9L)));
        support.describeNewAttachments(context("再看"));
        verify(gateway, never()).chat(any(), any(), any(), any(), any());
    }

    /**
     * 没有看图模型时原样抛出。
     */
    @Test
    void describe_mediaModelMissing_rethrows() {
        DialogueMessage current = appendUser("看一下");
        current.setAttachments(List.of(new Attachment(AttachmentType.IMAGE, "a.png", "", 9L)));
        when(files.selectByIds(any())).thenReturn(Result.success(List.of(
            file(9L, 1L, "a.png", "image/png", 10L))));
        when(files.content(9L)).thenReturn(ResponseEntity.ok(new ByteArrayResource(new byte[]{1, 2, 3})));
        when(gateway.chat(eq(ModelUse.MEDIA_DESCRIBE), isNull(), any(), isNull(), eq(List.of(ModelCapability.VISION))))
            .thenThrow(new BusinessException(RuntimeErrorCode.MEDIA_MODEL_MISSING));

        assertThatThrownBy(() -> support.describeNewAttachments(context("看一下")))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.MEDIA_MODEL_MISSING.code());
        verify(stateFacade, never()).flush(any());
    }

    /**
     * 描述阶段取过的图片，形态 A 再组内容块时不再读文件。
     */
    @Test
    void formA_readsImageContentOncePerTurn() {
        DialogueMessage current = appendUser("看一下");
        current.setAttachments(List.of(new Attachment(AttachmentType.IMAGE, "a.png", "", 9L)));
        when(files.selectByIds(any())).thenReturn(Result.success(List.of(
            file(9L, 1L, "a.png", "image/png", 10L))));
        when(files.content(9L)).thenReturn(ResponseEntity.ok(new ByteArrayResource(new byte[]{1, 2, 3})));
        when(gateway.chat(eq(ModelUse.MEDIA_DESCRIBE), isNull(), any(), isNull(), eq(List.of(ModelCapability.VISION))))
            .thenReturn(reply("一只猫"));

        support.describeNewAttachments(context("看一下"));
        assertThat(support.mediaParts(turn)).hasSize(1);
        assertThat(support.mediaParts(turn)).hasSize(1);

        verify(files, times(1)).content(9L);
        assertThat(turn.cachedImageDataUrl(9L)).startsWith("data:image/png;base64,");
    }

    private void assertInvalid(List<Long> fileIds, Result<List<FileObjectVo>> selected) {
        when(files.selectByIds(fileIds)).thenReturn(selected);
        assertThatThrownBy(() -> support.bindUserAttachments(request(fileIds), turn))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.ATTACHMENT_INVALID.code());
    }

    private DialogueMessage appendUser(String text) {
        DialogueMessage user = DialogueMessage.userText(text, "trace");
        turn.append(user);
        return user;
    }

    private TurnRequest request(List<Long> fileIds) {
        TurnRequest request = new TurnRequest();
        request.setUserInput("看一下");
        request.setFileIds(fileIds);
        return request;
    }

    private TurnContext context(String userInput) {
        TurnRequest request = new TurnRequest();
        request.setUserInput(userInput);
        return new TurnContext(request, turn);
    }

    private static DefaultTurnScope scope() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 1L, "trace", 0L);
        return TurnScopes.create(1L, 1L, "trace", fence, new ArrayList<>(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
    }

    private static FileObjectVo file(Long id, Long organId, String name, String contentType, Long size) {
        FileObjectVo file = new FileObjectVo();
        file.setId(id);
        file.setOrganId(organId);
        file.setName(name);
        file.setContentType(contentType);
        file.setSize(size);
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
