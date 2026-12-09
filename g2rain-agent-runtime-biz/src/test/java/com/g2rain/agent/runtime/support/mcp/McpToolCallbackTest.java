package com.g2rain.agent.runtime.support.mcp;

import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.mcp.registry.support.McpMeta;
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
 * {@link McpToolCallback}：registry 业务失败信号与普通 isError。
 */
class McpToolCallbackTest {

    @Test
    void businessMeta_throwsToolBusinessFailed() {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.callTool(any())).thenReturn(new McpSchema.CallToolResult(
            List.of(new McpSchema.TextContent("{\"ok\":false}")),
            true,
            null,
            Map.of(
                McpMeta.FAILURE, McpMeta.FAILURE_BUSINESS,
                McpMeta.ERROR_CODE, "system.50001",
                McpMeta.ERROR_MESSAGE, "分类不能为空"
            )
        ));

        McpToolCallback callback = new McpToolCallback(client, tool("save"));

        assertThatThrownBy(() -> callback.call("{}"))
            .isInstanceOf(BusinessException.class)
            .satisfies(ex -> {
                BusinessException business = (BusinessException) ex;
                assertThat(business.getErrorCode()).isEqualTo(RuntimeErrorCode.TOOL_BUSINESS_FAILED.code());
                assertThat(business.getKeyArgs()).containsEntry(McpToolCallback.ARG_CODE, "system.50001");
                assertThat(business.getKeyArgs()).containsEntry(McpToolCallback.ARG_MESSAGE, "分类不能为空");
                assertThat(business.getKeyArgs()).containsEntry(McpToolCallback.ARG_DATA, "{\"ok\":false}");
            });
    }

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
