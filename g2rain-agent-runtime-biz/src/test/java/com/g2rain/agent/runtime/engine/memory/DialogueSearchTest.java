package com.g2rain.agent.runtime.engine.memory;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.ChatMessageDao;
import com.g2rain.agent.runtime.dao.po.DialogueHit;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueScope;
import com.g2rain.agent.runtime.engine.state.StateCodec;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.support.PromptClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 历史对话检索只断言交给 Mapper 的条件。全文检索留到联调。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DialogueSearchTest {

    private ChatMessageDao dao;

    private DialogueSearch search;

    @BeforeEach
    void setUp() {
        dao = mock(ChatMessageDao.class);
        RuntimeProperties properties = new RuntimeProperties();
        properties.getState().setDialogueSearchPageSize(2);
        search = new DialogueSearch(dao, properties, new PromptClock());
    }

    @Test
    void keywords_mustAllMatch_inConversation_withDatesAndPage() {
        when(dao.searchDialogue(any(), nullable(String.class), nullable(Long.class), any(), nullable(Long.class),
            nullable(Long.class), anyInt(), anyInt())).thenReturn(List.of(hit("m1"), hit("m2"), hit("m3")));

        ZoneId zone = ZoneId.systemDefault();
        DialogueSearch.View result = search.search("订\"单 金额", null, "2026-12-01", "2026-12-02", 2, 9L, 7L, "c1",
            zone);

        zone = new PromptClock().zone(zone);
        Long since = LocalDate.parse("2026-12-01").atStartOfDay(zone).toInstant().toEpochMilli();
        Long until = LocalDate.parse("2026-12-03").atStartOfDay(zone).toInstant().toEpochMilli() - 1;
        verify(dao).searchDialogue(eq(9L), eq("c1"), isNull(), eq("+\"订单\" +\"金额\""), eq(since), eq(until), eq(2), eq(3));
        assertTrue(result.more());
        assertEquals(2, result.items().size());
        assertEquals(DialogueScope.CONVERSATION, result.scope());
        assertEquals(ModelHint.DIALOGUE_RECALL_NOTE.text(), result.note());
    }

    @Test
    void mine_usesCurrentUser_andNotAnotherConversation() {
        when(dao.searchDialogue(any(), nullable(String.class), nullable(Long.class), any(), nullable(Long.class),
            nullable(Long.class), anyInt(), anyInt())).thenReturn(List.of());

        search.search("订单 金额", "MINE", null, null, null, 9L, 7L, "c1", ZoneId.systemDefault());

        verify(dao).searchDialogue(eq(9L), isNull(), eq(7L), eq("+\"订单\" +\"金额\""), isNull(), isNull(), eq(0), eq(3));
    }

    @Test
    void invalidArguments_areRejected() {
        assertEquals(RuntimeErrorCode.DIALOGUE_SEARCH_INVALID, rejected("订", null, null, null, null).error());
        assertEquals(RuntimeErrorCode.DIALOGUE_SEARCH_INVALID, rejected("订单", "OTHER", null, null, null).error());
        assertEquals(RuntimeErrorCode.DIALOGUE_SEARCH_INVALID, rejected("订单", null, "12-01", null, null).error());
        assertEquals(RuntimeErrorCode.DIALOGUE_SEARCH_INVALID, rejected("订单", null, "2026-12-03", "2026-12-01", 1).error());
        assertEquals(RuntimeErrorCode.DIALOGUE_SEARCH_INVALID, rejected("订单", null, null, null, 0).error());
        verify(dao, never()).searchDialogue(any(), nullable(String.class), nullable(Long.class), any(),
            nullable(Long.class), nullable(Long.class), anyInt(), anyInt());
    }

    @Test
    void hit_withImageAttachment_exposesFileId() {
        DialogueHit withImage = hit("m1");
        withImage.setAttachments(StateCodec.attachmentsJson(List.of(
            new Attachment(AttachmentType.IMAGE, "a.png", "一只猫", 9L))));
        when(dao.searchDialogue(any(), nullable(String.class), nullable(Long.class), any(), nullable(Long.class),
            nullable(Long.class), anyInt(), anyInt())).thenReturn(List.of(withImage));

        DialogueSearch.View result = search.search("订单 金额", null, null, null, null, 9L, 7L, "c1",
            ZoneId.systemDefault());

        assertEquals(1, result.items().size());
        var files = result.items().getFirst().files();
        assertNotNull(files);
        assertEquals(9L, files.getFirst().fileId());
    }

    private ToolRejectedException rejected(String keywords, String scope, String since, String until, Integer page) {
        return assertThrows(ToolRejectedException.class,
            () -> search.search(keywords, scope, since, until, page, 9L, 7L, "c1", ZoneId.systemDefault()));
    }

    private static DialogueHit hit(String id) {
        DialogueHit hit = new DialogueHit();
        hit.setMessageId(id);
        hit.setConversationId("c1");
        hit.setRole("USER");
        hit.setContent("订单金额");
        hit.setCreatedAtMs(1L);
        return hit;
    }
}
