package com.g2rain.agent.runtime.engine.tools.guard;

import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.tool.Observation;
import com.g2rain.agent.runtime.domain.tool.ToolCall;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.domain.tool.ToolInvokeRequest;
import com.g2rain.agent.runtime.domain.tool.ToolResult;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link EvidenceInterceptor}：能力工具与业务工具一样落证据，其余内置工具不落。
 *
 * @author alpha
 * @since 2026/11/30
 */
class EvidenceInterceptorTest {

    private RuntimeStateFacade stateFacade;

    private EvidenceInterceptor interceptor;

    private ToolExecutionContext context;

    private NodeScope scope;

    @BeforeEach
    void setUp() {
        stateFacade = mock(RuntimeStateFacade.class);
        interceptor = new EvidenceInterceptor(stateFacade);
        context = mock(ToolExecutionContext.class);
        scope = mock(NodeScope.class);
        when(context.scope()).thenReturn(scope);
        when(context.contract()).thenReturn(null);
    }

    @Test
    void capabilityTool_recordsReadOnlyEvidence() {
        ToolInvokeRequest request = request("builtin_web_fetch", BuiltinToolCategory.CAPABILITY,
            BuiltinToolAction.CAPABILITY);
        Observation observation = Observation.success("ok",
            JsonCodecFactory.instance().str2node("{\"title\":\"示例\"}"));

        interceptor.after(request, observation);

        ArgumentCaptor<ToolCall> call = ArgumentCaptor.forClass(ToolCall.class);
        ArgumentCaptor<ToolResult> result = ArgumentCaptor.forClass(ToolResult.class);
        verify(stateFacade).record(eq(scope), call.capture(), result.capture());
        assertThat(call.getValue().toolName()).isEqualTo("builtin_web_fetch");
        assertThat(call.getValue().sideEffect()).isEqualTo(SideEffect.NONE);
        assertThat(result.getValue().payload()).isEqualTo(observation.data());
    }

    @Test
    void controlTool_recordsNothing() {
        ToolInvokeRequest request = request("builtin_node_finish", BuiltinToolCategory.CONTROL,
            BuiltinToolAction.FINISH);

        interceptor.after(request, Observation.success("ok", null));

        verify(stateFacade, never()).record(any(), any(), any());
    }

    private ToolInvokeRequest request(String name, BuiltinToolCategory category, BuiltinToolAction action) {
        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn(name);
        ToolCallback delegate = mock(ToolCallback.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        BuiltinToolCallback callback = new BuiltinToolCallback(delegate, category, action, RuntimeMessage.STEP_TOOL);
        return new ToolInvokeRequest(context, callback, "{}");
    }
}
