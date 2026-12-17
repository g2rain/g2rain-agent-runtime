package com.g2rain.agent.runtime.engine.model;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.event.EventPublisher;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.enums.MessageRole;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.support.SupportConstants;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("DefaultModelGateway 响应头写入模型容量")
class DefaultModelGatewayCapacityHeaderTest {

    @Test
    @DisplayName("成功响应头按模型写入；两模型互不覆盖")
    void successWritesPerModel() throws Exception {
        DefaultTurnScope turn = turn();
        StepEvents stepEvents = new StepEvents(mock(EventPublisher.class));
        DefaultModelGateway gateway = gateway(stepEvents, server -> {
            server.expect(requestTo("http://model/v1/chat/completions"))
                .andRespond(withSuccess(body(), MediaType.APPLICATION_JSON)
                    .header(SupportConstants.HEADER_MODEL, "model-a")
                    .header(SupportConstants.HEADER_CONTEXT_WINDOW, "16000")
                    .header(SupportConstants.HEADER_MAX_TOKENS, "1000")
                    .header(SupportConstants.HEADER_VISION, "true")
                    .header(SupportConstants.HEADER_VIDEO, "false"));
            server.expect(requestTo("http://model/v1/chat/completions"))
                .andRespond(withSuccess(body(), MediaType.APPLICATION_JSON)
                    .header(SupportConstants.HEADER_MODEL, "model-b")
                    .header(SupportConstants.HEADER_CONTEXT_WINDOW, "32000")
                    .header(SupportConstants.HEADER_MAX_TOKENS, "2000"));
        });

        ScopedValue.where(StepEvents.TURN, turn).call(() -> {
            gateway.chat(ModelUse.REACT, "model-a", request());
            gateway.chat(ModelUse.REACT, "model-b", request());
            return null;
        });

        assertThat(turn.modelCapacity("model-a"))
            .isEqualTo(new ModelCapacity(16000, 1000, true, false));
        assertThat(turn.modelCapacity("model-b"))
            .isEqualTo(new ModelCapacity(32000, 2000, null, null));
        assertThat(turn.defaultSelectedModel()).isNull();
    }

    @Test
    @DisplayName("未指定模型时记下缺省选中模型名")
    void blankModelRecordsDefaultSelected() throws Exception {
        DefaultTurnScope turn = turn();
        StepEvents stepEvents = new StepEvents(mock(EventPublisher.class));
        DefaultModelGateway gateway = gateway(stepEvents, server ->
            server.expect(requestTo("http://model/v1/chat/completions"))
                .andRespond(withSuccess(body(), MediaType.APPLICATION_JSON)
                    .header(SupportConstants.HEADER_MODEL, "picked-default")
                    .header(SupportConstants.HEADER_CONTEXT_WINDOW, "64000"))
        );

        ScopedValue.where(StepEvents.TURN, turn).call(() -> {
            gateway.chat(ModelUse.REACT, null, request());
            return null;
        });

        assertThat(turn.defaultSelectedModel()).isEqualTo("picked-default");
        assertThat(turn.modelCapacity("picked-default").contextWindow()).isEqualTo(64000);
    }

    @Test
    @DisplayName("无 X-G2rain-Model 头不写")
    void noModelHeaderSkips() throws Exception {
        DefaultTurnScope turn = turn();
        StepEvents stepEvents = new StepEvents(mock(EventPublisher.class));
        DefaultModelGateway gateway = gateway(stepEvents, server ->
            server.expect(requestTo("http://model/v1/chat/completions"))
                .andRespond(withSuccess(body(), MediaType.APPLICATION_JSON)
                    .header(SupportConstants.HEADER_CONTEXT_WINDOW, "16000"))
        );

        ScopedValue.where(StepEvents.TURN, turn).call(() -> {
            gateway.chat(ModelUse.REACT, "model-a", request());
            return null;
        });

        assertThat(turn.modelCapacities()).isEmpty();
        assertThat(turn.defaultSelectedModel()).isNull();
    }

    @Test
    @DisplayName("失败响应也可从响应头写入容量")
    void failureWritesFromResponseHeaders() throws Exception {
        DefaultTurnScope turn = turn();
        StepEvents stepEvents = new StepEvents(mock(EventPublisher.class));
        DefaultModelGateway gateway = gateway(stepEvents, server ->
            server.expect(requestTo("http://model/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("""
                        {"error":{"message":"overflow","type":"invalid_request_error","code":"model_nexus.40012"}}
                        """)
                    .header(SupportConstants.HEADER_MODEL, "model-a")
                    .header(SupportConstants.HEADER_CONTEXT_WINDOW, "8000"))
        );

        try {
            ScopedValue.where(StepEvents.TURN, turn).call(() -> {
                gateway.chat(ModelUse.REACT, "model-a", request());
                return null;
            });
        } catch (RuntimeException _) {
            // 预期失败，容量仍应写入
        }

        assertThat(turn.modelCapacity("model-a").contextWindow()).isEqualTo(8000);
    }

    @Test
    @DisplayName("未绑定 TURN 时不写")
    void unboundTurnSkips() {
        StepEvents stepEvents = new StepEvents(mock(EventPublisher.class));
        DefaultModelGateway gateway = gateway(stepEvents, server ->
            server.expect(requestTo("http://model/v1/chat/completions"))
                .andRespond(withSuccess(body(), MediaType.APPLICATION_JSON)
                    .header(SupportConstants.HEADER_MODEL, "model-a")
                    .header(SupportConstants.HEADER_CONTEXT_WINDOW, "16000"))
        );

        gateway.chat(ModelUse.REACT, "model-a", request());
        // 无 TURN 时 StepEvents 静默跳过；此处只验证不抛
    }

    private static DefaultModelGateway gateway(StepEvents stepEvents, ServerSetup setup) {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://model");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        setup.configure(server);
        RuntimeProperties properties = new RuntimeProperties();
        return new DefaultModelGateway(builder.build(), properties, stepEvents, new TokenMeter(properties));
    }

    private static DefaultTurnScope turn() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 1L, "trace", 1L);
        return TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
    }

    private static ChatCompletionRequest request() {
        ChatCompletionRequest request = new ChatCompletionRequest();
        ChatMessage message = new ChatMessage();
        message.setRole(MessageRole.USER);
        message.setContent("hi");
        request.setMessages(List.of(message));
        return request;
    }

    private static String body() {
        ChatMessage message = new ChatMessage();
        message.setRole(MessageRole.ASSISTANT);
        message.setContent("ok");
        ChatCompletionChoice choice = new ChatCompletionChoice();
        choice.setMessage(message);
        choice.setFinishReason("stop");
        ChatCompletionResponse response = new ChatCompletionResponse();
        response.setModel("echo");
        response.setChoices(List.of(choice));
        return JsonCodecFactory.instance().obj2str(response);
    }

    @FunctionalInterface
    private interface ServerSetup {
        void configure(MockRestServiceServer server);
    }
}
