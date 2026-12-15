package com.g2rain.agent.runtime.engine.flow.execute;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.execute.ExecutorResult;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.GraphStep;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.flow.graph.EffectHandler;
import com.g2rain.agent.runtime.engine.flow.graph.GraphEffect;
import com.g2rain.agent.runtime.engine.flow.graph.GraphKernel;
import com.g2rain.agent.runtime.engine.flow.graph.GraphTransitionReducer;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultTaskGraphExecutor} 缺任务、整图结束与状态回写。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultTaskGraphExecutorTest {

    private GraphKernel graphKernel;
    private EffectHandler effectHandler;
    private GraphTransitionReducer reducer;
    private DefaultTaskGraphExecutor executor;

    @BeforeEach
    void setUp() {
        graphKernel = mock(GraphKernel.class);
        effectHandler = mock(EffectHandler.class);
        reducer = mock(GraphTransitionReducer.class);
        executor = new DefaultTaskGraphExecutor(graphKernel, effectHandler, reducer, new RuntimeProperties(),
            mock(ModelGateway.class));
    }

    /**
     * 无任务：标 failed，不进调度。
     */
    @Test
    void missingTask_marksFailed() {
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.empty());
        TurnContext context = new TurnContext(request(), turn);

        executor.execute(context);

        assertThat(context.isFailed()).isTrue();
        verify(graphKernel, never()).next(any());
    }

    /**
     * 空闲收口成功：写回任务状态与焦点，并挂到上下文。
     */
    @Test
    void haltSucceeded_writesStatusFocusAndResult() {
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setStatus(TaskStatus.RUNNING);
        TurnScope turn = mock(TurnScope.class);
        when(turn.task()).thenReturn(Optional.of(meta));
        when(turn.graph()).thenReturn(new TaskGraph());
        when(turn.conversation()).thenReturn(new ConversationFence("c1", "u1", "t1", 1L, "trace", 0L));
        TurnContext context = new TurnContext(request(), turn);

        when(graphKernel.next(any())).thenReturn(new GraphKernel.Decision(new GraphStep.ResolveIdle()));
        ExecutorResult result = new ExecutorResult(TaskStatus.SUCCEEDED, "n1");
        when(reducer.reduce(any(), any())).thenReturn(List.of(new GraphEffect.Halt(result)));
        doAnswer(invocation -> {
            GraphFrame frame = invocation.getArgument(0);
            List<GraphEffect> effects = invocation.getArgument(1);
            for (GraphEffect effect : effects) {
                if (effect instanceof GraphEffect.Halt halt) {
                    frame.halt(halt.result());
                    meta.setStatus(halt.result().status());
                    String id = halt.result().currentNodeId();
                    if (id != null && !id.isBlank()) {
                        frame.turn().focus(id);
                    }
                }
            }
            return null;
        }).when(effectHandler).apply(any(), any());

        executor.execute(context);

        assertThat(meta.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        verify(turn).focus("n1");
        assertThat(context.getExecutorResult()).isEqualTo(result);
    }

    private static TurnRequest request() {
        TurnRequest request = new TurnRequest();
        request.setChannel("web");
        return request;
    }
}
