package com.g2rain.agent.runtime.engine.flow.decision;

import com.g2rain.agent.runtime.client.FileObjectClient;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.decision.IntentResult;
import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.decision.TurnScene;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.basis.vo.FileObjectVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.model.Result;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ContentPart;
import com.g2rain.model.nexus.enums.ModelCapability;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ResponseEntity;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 意图分类的形态 A / 形态 B：未指定模型时带内容块并声明能力，指定模型时按已知容量决定。
 *
 * @author alpha
 * @since 2026/12/17
 */
class DefaultIntentClassifierMediaTest {

    private ModelGateway gateway;

    private DefaultIntentClassifier classifier;

    private DefaultTurnScope turn;

    @BeforeEach
    void setUp() {
        FileObjectClient files = mock(FileObjectClient.class);
        gateway = mock(ModelGateway.class);
        TurnMediaSupport media = new TurnMediaSupport(files, gateway, new RuntimeProperties(),
            mock(RuntimeStateFacade.class), mock(com.g2rain.agent.runtime.service.MediaGenerationService.class));
        classifier = new DefaultIntentClassifier(gateway, new PromptClock(), media);
        turn = scope();
        DialogueMessage user = DialogueMessage.userText("看这张图", "trace");
        user.setAttachments(List.of(new Attachment(AttachmentType.IMAGE, "a.png", "一只猫", 9L)));
        turn.append(user);
        when(files.selectByIds(any())).thenReturn(Result.success(List.of(image())));
        when(files.content(9L)).thenReturn(ResponseEntity.ok(new ByteArrayResource(new byte[]{1, 2, 3})));
    }

    /**
     * 未指定模型：带图片块并声明 vision，由模型服务选能看的模型。
     */
    @Test
    void classify_noModel_formAWithRequire() {
        List<ChatCompletionRequest> seen = new ArrayList<>();
        List<List<ModelCapability>> requires = new ArrayList<>();
        when(gateway.chatObject(any(), any(), any(), eq(IntentResult.class), anyList())).thenAnswer(invocation -> {
            seen.add(invocation.getArgument(2));
            requires.add(invocation.getArgument(4));
            return reply();
        });

        IntentResult result = classifier.classify(request(null));

        assertThat(result.getMode()).isEqualTo(TurnMode.REPLY_ONLY);
        assertThat(userOf(seen.getFirst()).getParts()).singleElement()
            .extracting(ContentPart::type).isEqualTo(ContentPart.TYPE_IMAGE_URL);
        assertThat(requires.getFirst()).containsExactly(ModelCapability.VISION);
        assertThat(turn.mediaFormB()).isFalse();
    }

    /**
     * 指定了模型且容量未知：直接形态 B，只带描述，不声明能力。
     */
    @Test
    void classify_specifiedModelUnknownCapacity_formBWithoutRequire() {
        List<ChatCompletionRequest> seen = new ArrayList<>();
        List<List<ModelCapability>> requires = new ArrayList<>();
        when(gateway.chatObject(any(), any(), any(), eq(IntentResult.class), anyList())).thenAnswer(invocation -> {
            seen.add(invocation.getArgument(2));
            requires.add(invocation.getArgument(4));
            return reply();
        });

        classifier.classify(request("demo-model"));

        assertThat(userOf(seen.getFirst()).getParts()).isNull();
        assertThat(requires.getFirst()).isEmpty();
    }

    /**
     * 仍收到不支持输入：本轮改形态 B，去掉内容块与能力声明再问一次。
     */
    @Test
    void classify_inputUnsupported_retriesFormBWithoutParts() {
        List<ChatCompletionRequest> seen = new ArrayList<>();
        List<List<ModelCapability>> requires = new ArrayList<>();
        when(gateway.chatObject(any(), any(), any(), eq(IntentResult.class), anyList())).thenAnswer(invocation -> {
            seen.add(invocation.getArgument(2));
            requires.add(invocation.getArgument(4));
            if (seen.size() == 1) {
                throw new BusinessException(RuntimeErrorCode.MODEL_INPUT_UNSUPPORTED);
            }
            return reply();
        });

        IntentResult result = classifier.classify(request(null));

        assertThat(result.getMode()).isEqualTo(TurnMode.REPLY_ONLY);
        assertThat(userOf(seen.getFirst()).getParts()).isNotEmpty();
        assertThat(userOf(seen.get(1)).getParts()).isNull();
        assertThat(requires.get(1)).isEmpty();
        assertThat(turn.mediaFormB()).isTrue();
    }

    private IntentRequest request(@Nullable String model) {
        return new IntentRequest(TurnScene.FRESH, false, "看这张图", null, null,
            List.of(), null, List.of(), List.of(), null, model, ZoneId.systemDefault(), turn);
    }

    private static ChatMessage userOf(ChatCompletionRequest request) {
        return request.getMessages().get(1);
    }

    private static IntentResult reply() {
        IntentResult result = new IntentResult();
        result.setMode(TurnMode.REPLY_ONLY);
        return result;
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

    private static DefaultTurnScope scope() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 1L, "trace", 0L);
        return TurnScopes.create(1L, 1L, "trace", fence, new ArrayList<>(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
    }
}
