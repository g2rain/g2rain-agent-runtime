package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.react.ReActLoopContext;
import com.g2rain.agent.runtime.domain.react.ReActLoopResult;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.state.DefaultNodeScope;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.engine.tools.ToolInvoker;
import com.g2rain.agent.runtime.engine.tools.finish.NodeFinisher;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.enums.MessageRole;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultReActLoop} 上下文过长按 overflow-retries 重试。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DefaultReActLoopOverflowTest {

    /** 第一次上下文过长，按新窗口重装后成功，节点继续，不再抛这个错误码。 */
    @Test
    void retriesOnceThenContinues() {
        ModelGateway modelGateway = mock(ModelGateway.class);
        when(modelGateway.chat(any(), any(), any(), nullable(Integer.class), anyList()))
            .thenThrow(new BusinessException(RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW))
            .thenReturn(reply());
        PromptAssembler.Round round = mock(PromptAssembler.Round.class);
        PromptAssembler promptAssembler = assembler(round);
        HistoryCompactor historyCompactor = compactor();
        DefaultReActLoop loop = loop(modelGateway, promptAssembler, historyCompactor, 1);

        ReActLoopResult result = loop.run(context());

        assertThat(result.errorCode()).isNotEqualTo(RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW.code());
        verify(modelGateway, times(2)).chat(any(), any(), any(), nullable(Integer.class), anyList());
        ArgumentCaptor<Integer> keep = ArgumentCaptor.forClass(Integer.class);
        verify(historyCompactor, times(2)).compact(any(), eq(100), keep.capture(), any(), any());
        assertThat(keep.getAllValues()).containsExactly(2, 1);
        ArgumentCaptor<Integer> dataBudget = ArgumentCaptor.forClass(Integer.class);
        verify(round).assemble(dataBudget.capture());
        assertThat(dataBudget.getValue()).isEqualTo(50);
    }

    /** 重试次数用尽后仍然上下文过长，把这个错误抛出去。 */
    @Test
    void secondOverflow_thrown() {
        ModelGateway modelGateway = mock(ModelGateway.class);
        when(modelGateway.chat(any(), any(), any(), nullable(Integer.class), anyList()))
            .thenThrow(new BusinessException(RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW));
        DefaultReActLoop loop = loop(modelGateway, assembler(mock(PromptAssembler.Round.class)), compactor(), 1);

        assertThatThrownBy(() -> loop.run(context()))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW.code());
        verify(modelGateway, times(2)).chat(any(), any(), any(), nullable(Integer.class), anyList());
    }

    /** overflow-retries=0 时不重试，首次溢出即抛出。 */
    @Test
    void zeroRetries_throwsImmediately() {
        ModelGateway modelGateway = mock(ModelGateway.class);
        when(modelGateway.chat(any(), any(), any(), nullable(Integer.class), anyList()))
            .thenThrow(new BusinessException(RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW));
        DefaultReActLoop loop = loop(modelGateway, assembler(mock(PromptAssembler.Round.class)), compactor(), 0);

        assertThatThrownBy(() -> loop.run(context()))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW.code());
        verify(modelGateway, times(1)).chat(any(), any(), any(), nullable(Integer.class), anyList());
    }

    private static DefaultReActLoop loop(ModelGateway modelGateway, PromptAssembler promptAssembler,
                                         HistoryCompactor historyCompactor, int overflowRetries) {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getReact().setMaxRounds(1);
        properties.getModel().setOverflowRetries(overflowRetries);
        EvidenceReader evidenceReader = mock(EvidenceReader.class);
        when(evidenceReader.upstreamExtracts(any())).thenReturn(List.of());
        StepEvents stepEvents = mock(StepEvents.class);
        when(stepEvents.start(any(), any(), any(), any())).thenReturn("step");
        return new DefaultReActLoop(properties, modelGateway, mock(ToolInvoker.class), mock(RuntimeStateFacade.class),
            promptAssembler, evidenceReader, stepEvents, mock(NodeFinisher.class), historyCompactor,
            mock(com.g2rain.agent.runtime.support.token.TokenMeter.class));
    }

    private static PromptAssembler assembler(PromptAssembler.Round round) {
        when(round.budget()).thenReturn(new PromptBudget(100, 100, 50));
        when(round.assemble()).thenReturn(mock(ChatCompletionRequest.class));
        when(round.assemble(anyInt())).thenReturn(mock(ChatCompletionRequest.class));
        PromptAssembler promptAssembler = mock(PromptAssembler.class);
        when(promptAssembler.prepare(any())).thenReturn(round);
        return promptAssembler;
    }

    private static HistoryCompactor compactor() {
        HistoryCompactor historyCompactor = mock(HistoryCompactor.class);
        when(historyCompactor.compact(any(), anyInt(), anyInt(), any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        return historyCompactor;
    }

    private static ReActLoopContext context() {
        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        node.setSkillKey("skill");
        node.setStatus(NodeStatus.RUNNING);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setCurrentNodeId("n1");
        ConversationFence fence = new ConversationFence("c1", "u1", "t1", 1L, "trace", 1L);
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            meta, graph, null, new HashMap<>(), null, new HashMap<>(), 60);
        DefaultNodeScope scope = new DefaultNodeScope(turn, "n1", Map.of(), Map.of(), Map.of(), new ArrayList<>(),
            new ArrayList<>(), 0, 0L);
        TurnScope turnView = turn;
        GraphFrame frame = new GraphFrame(turnView, List.of(), null, null, null, null, null);
        return new ReActLoopContext(frame, node, scope, new ArrayList<>(), List.of());
    }

    private static ChatCompletionResponse reply() {
        ChatMessage message = new ChatMessage();
        message.setRole(MessageRole.ASSISTANT);
        message.setContent("done");
        ChatCompletionChoice choice = new ChatCompletionChoice();
        choice.setMessage(message);
        choice.setFinishReason("stop");
        ChatCompletionResponse response = new ChatCompletionResponse();
        response.setChoices(List.of(choice));
        return response;
    }
}
