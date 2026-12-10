package com.g2rain.agent.runtime.support.mcp;

import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.common.exception.BusinessException;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link McpToolCallback}：isError 一律 MCP_TOOL_ERROR。
 */
class McpToolCallbackTest {

    @Test
    void plainIsError_throwsMcpToolError() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.callTool(any())).thenReturn(new McpSchema.CallToolResult(
            List.of(new McpSchema.TextContent("boom")), true, null, Map.of()
        ));

        McpToolCallback callback = new McpToolCallback(client, tool("search"));

        assertThatThrownBy(() -> callback.call("{}"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException business = (BusinessException) ex;
                assertThat(business.getErrorCode()).isEqualTo(RuntimeErrorCode.MCP_TOOL_ERROR.code());
                assertThat(business.getMessage()).isEqualTo("boom");
            });
    }

    private static McpSchema.Tool tool(String name) {
        return McpSchema.Tool.builder(name, Map.of()).build();
    }
}
