package com.g2rain.agent.runtime.support;

import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeUtilsArrayArgsTest {

    private static final String SCHEMA = """
        {"type":"object","properties":{
          "suggestions":{"type":"array","items":{"type":"string"}},
          "title":{"type":"string"}}}
        """;

    @Test
    void arrayPassedAsString_shouldBeRestored() {
        String input = "{\"suggestions\":\"\\n[\\\"新建分类\\\",\\\"发布文章\\\"]\\n\",\"title\":\"[x]\"}";
        assertEquals("{\"suggestions\":[\"新建分类\",\"发布文章\"],\"title\":\"[x]\"}", normalize(input));
    }

    @Test
    void realArray_shouldStayAsIs() {
        String input = "{\"suggestions\":[\"a\"]}";
        assertSame(input, normalize(input));
    }

    @Test
    void unparsableString_shouldStayAsIs() {
        String input = "{\"suggestions\":\"[a, b\"}";
        assertSame(input, normalize(input));
    }

    @Test
    void invalidInput_shouldStayAsIs() {
        String input = "not json";
        assertSame(input, normalize(input));
    }

    /**
     * 经内置回调走数组入参归一化；委托方原样返回归一化后的入参。
     *
     * @param input 模型给出的入参
     * @return 归一化后的入参
     */
    private static String normalize(String input) {
        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.inputSchema()).thenReturn(SCHEMA);
        ToolCallback delegate = mock(ToolCallback.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(delegate.call(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        BuiltinToolCallback callback = new BuiltinToolCallback(delegate, null, null, RuntimeMessage.STEP_TOOL);
        return callback.call(input);
    }
}
