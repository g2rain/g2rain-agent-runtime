package com.g2rain.agent.runtime.engine.model;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.model.Result;
import com.g2rain.model.nexus.vo.ModelCapabilityVo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("DefaultModelGateway.capability")
class DefaultModelGatewayCapabilityTest {

    @Test
    @DisplayName("按 modelName 匹配；失败返回 null")
    void matchesByNameAndFailsSoftly() {
        ModelCapabilityVo matched = vo("m1", false, 8192, 2048);
        ModelCapabilityVo other = vo("m2", true, 4096, 1024);
        DefaultModelGateway gateway = gateway(Result.success(List.of(matched, other)));

        ModelCapabilityVo found = gateway.capability("m1");
        assertThat(found).isNotNull();
        assertThat(found.getModelName()).isEqualTo("m1");
        assertThat(found.getContextWindow()).isEqualTo(8192);

        assertThat(gateway(Result.success(List.of(other))).capability("missing")).isNull();
    }

    @Test
    @DisplayName("model 为空时取 defaultFlag")
    void picksDefaultWhenModelBlank() {
        ModelCapabilityVo matched = vo("m1", false, 8192, 2048);
        ModelCapabilityVo def = vo("m2", true, 4096, 1024);
        DefaultModelGateway gateway = gateway(Result.success(List.of(matched, def)));

        ModelCapabilityVo found = gateway.capability(null);
        assertThat(found).isNotNull();
        assertThat(found.getModelName()).isEqualTo("m2");
    }

    private static DefaultModelGateway gateway(Result<List<ModelCapabilityVo>> result) {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://model");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://model/model_service_profile/capabilities"))
            .andRespond(withSuccess(JsonCodecFactory.instance().obj2str(result), MediaType.APPLICATION_JSON));
        RuntimeProperties properties = new RuntimeProperties();
        return new DefaultModelGateway(builder.build(), properties, mock(StepEvents.class), new TokenMeter(properties));
    }

    private static ModelCapabilityVo vo(String name, boolean defaultFlag, int window, int maxTokens) {
        ModelCapabilityVo vo = new ModelCapabilityVo();
        vo.setModelName(name);
        vo.setDefaultFlag(defaultFlag);
        vo.setContextWindow(window);
        vo.setMaxTokens(maxTokens);
        return vo;
    }
}
