package com.g2rain.agent.runtime.engine.model;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.enums.MessageRole;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("DefaultModelGateway temperature")
class DefaultModelGatewayTemperatureTest {

    @Test
    @DisplayName("请求已设置的 temperature 不被覆盖")
    void keepsRequestTemperature() {
        assertThat(exchange(0.7, request(0.3)).getTemperature()).isEqualTo(0.3);
    }

    @Test
    @DisplayName("请求未设置时填配置缺省值")
    void fillsConfiguredTemperatureWhenMissing() {
        assertThat(exchange(0.2, request(null)).getTemperature()).isEqualTo(0.2);
    }

    private static ChatCompletionRequest exchange(double configured, ChatCompletionRequest request) {
        AtomicReference<ChatCompletionRequest> captured = new AtomicReference<>();
        RestClient.Builder builder = RestClient.builder().baseUrl("http://model");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://model/v1/chat/completions"))
            .andExpect(req -> captured.set(readBody(req)))
            .andRespond(withSuccess(JsonCodecFactory.instance().obj2str(okResponse()), MediaType.APPLICATION_JSON));

        RuntimeProperties properties = new RuntimeProperties();
        properties.getModel().setTemperature(configured);
        DefaultModelGateway gateway = new DefaultModelGateway(builder.build(), properties, mock(StepEvents.class),
            new TokenMeter(properties));
        gateway.chat(ModelUse.REACT, "m1", request);
        server.verify();
        return captured.get();
    }

    private static ChatCompletionRequest readBody(ClientHttpRequest request) {
        MockClientHttpRequest mock = (MockClientHttpRequest) request;
        return JsonCodecFactory.instance().str2obj(mock.getBodyAsString(), ChatCompletionRequest.class);
    }

    private static ChatCompletionRequest request(Double temperature) {
        ChatCompletionRequest request = new ChatCompletionRequest();
        request.setModel("m1");
        request.setTemperature(temperature);
        ChatMessage message = new ChatMessage();
        message.setRole(MessageRole.USER);
        message.setContent("hi");
        request.setMessages(List.of(message));
        return request;
    }

    private static ChatCompletionResponse okResponse() {
        ChatMessage message = new ChatMessage();
        message.setRole(MessageRole.ASSISTANT);
        message.setContent("ok");
        ChatCompletionChoice choice = new ChatCompletionChoice();
        choice.setMessage(message);
        choice.setFinishReason("stop");
        ChatCompletionResponse response = new ChatCompletionResponse();
        response.setChoices(List.of(choice));
        return response;
    }
}
