package com.g2rain.agent.runtime.engine.tools.builtin;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.ChatMessageDao;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueScope;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.memory.DialogueSearch;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.PromptClock;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 历史对话检索的记账摘要用解析后的范围。
 *
 * @author alpha
 * @since 2026/12/8
 */
class SessionBuiltinToolsTest {

    @Test
    void recapUsesParsedScope() {
        ChatMessageDao dao = mock(ChatMessageDao.class);
        when(dao.searchDialogue(any(), nullable(String.class), nullable(Long.class), any(), nullable(Long.class),
            nullable(Long.class), anyInt(), anyInt())).thenReturn(List.of());
        SessionBuiltinTools tools = new SessionBuiltinTools(new DialogueSearch(dao, new RuntimeProperties(), new PromptClock()));
        TurnScope turn = mock(TurnScope.class);
        when(turn.organId()).thenReturn(9L);
        when(turn.userId()).thenReturn(7L);
        when(turn.zone()).thenReturn(ZoneId.systemDefault());
        GraphFrame frame = mock(GraphFrame.class);
        when(frame.turn()).thenReturn(turn);
        ToolExecutionContext ctx = mock(ToolExecutionContext.class);
        when(ctx.getFrame()).thenReturn(frame);
        when(ctx.getConversationId()).thenReturn("c1");

        DialogueSearch.View view = tools.dialogueSearch("订单 金额", "MINE", null, null, null,
            ToolExecutionContexts.toSpring(ctx));

        assertThat(view.scope()).isEqualTo(DialogueScope.MINE);
        verify(ctx).recap(ModelHint.DIALOGUE_SEARCH_MARK.text(
            "keywords", "订单 金额",
            "scope", DialogueScope.MINE.name(),
            "page", "1"));
    }
}
