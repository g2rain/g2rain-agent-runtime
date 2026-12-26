package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentStatus;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@code prior.files}：会话里出现过的图片、视频直接取自对话消息，任务记录里没有也能引用。
 *
 * @author alpha
 * @since 2026/12/26
 */
class ReactProjectionFactoryPriorFilesTest {

    private final RuntimeProperties properties = new RuntimeProperties();

    @Test
    void files_comeFromDialogueWithoutTaskRecord() {
        List<DialogueMessage> dialogue = List.of(
            message(DialogueRole.USER, new Attachment(AttachmentType.IMAGE, "jacket.png", "深橄榄绿色夹克", 100L)),
            message(DialogueRole.AGENT, new Attachment(AttachmentType.IMAGE, "generated.png", "", 200L)),
            // 生成中：没有 fileId，不列出
            message(DialogueRole.AGENT,
                new Attachment(AttachmentType.VIDEO, "", "", null, 9L, AttachmentStatus.GENERATING)),
            message(DialogueRole.AGENT, new Attachment(AttachmentType.REPORT, "r", "x", 300L)));

        assertThat(filesOf(dialogue)).containsExactly(
            new ReactProjection.ConversationFileView(100L, "IMAGE", "jacket.png", "USER", "深橄榄绿色夹克"),
            new ReactProjection.ConversationFileView(200L, "IMAGE", "generated.png", "AGENT", null));
    }

    @Test
    void files_keepMostRecent() {
        properties.getState().setPriorFilesMax(2);
        List<DialogueMessage> dialogue = List.of(image(1L), image(2L), image(3L), image(1L));

        assertThat(filesOf(dialogue)).extracting(ReactProjection.ConversationFileView::fileId)
            .containsExactly(3L, 1L);
    }

    private List<ReactProjection.ConversationFileView> filesOf(List<DialogueMessage> dialogue) {
        TurnScope turn = mock(TurnScope.class);
        when(turn.graph()).thenReturn(new TaskGraph());
        when(turn.prior()).thenReturn(Optional.of(new Prior(List.of(), Map.of())));
        when(turn.allDialogue()).thenReturn(dialogue);
        NodeScope node = mock(NodeScope.class);
        when(node.turn()).thenReturn(turn);
        when(node.nodeId()).thenReturn("n1");
        ReactProjectionFactory factory = new ReactProjectionFactory(mock(PhaseHint.class), properties,
            mock(RuntimeStateFacade.class), new CapabilityCatalog(List.of()), new TokenMeter(properties));
        PromptAssembleRequest request = new PromptAssembleRequest(
            List.of(), List.of(), node, "n1", List.of(), "手册", "目标", "诉求", null, "人设", null,
            new SkillContract(), null, false, List.of(), null, null);

        return factory.blocks(request).stream()
            .filter(block -> block.tag() == ReactProjection.BlockTag.PRIOR)
            .map(block -> ((ReactProjection.PriorView) block.payload()).files())
            .findFirst()
            .orElseThrow();
    }

    private static DialogueMessage image(Long fileId) {
        return message(DialogueRole.USER, new Attachment(AttachmentType.IMAGE, "a.png", "", fileId));
    }

    private static DialogueMessage message(DialogueRole role, Attachment attachment) {
        DialogueMessage message = new DialogueMessage(role, "");
        message.setAttachments(List.of(attachment));
        return message;
    }
}
