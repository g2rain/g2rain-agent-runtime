package com.g2rain.agent.runtime.engine.model;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.model.nexus.dto.EmbeddingsRequest;
import com.g2rain.model.nexus.enums.NexusErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

/**
 * 模型错误按语义类别归入 runtime 错误码，可立即重试的类别按配置重试。
 *
 * @author alpha
 * @since 2026/12/7
 */
class DefaultModelGatewayClassifyTest {

    @Test
    void quotaAndRateLimit() {
        assertThat(exchange(429, "insufficient_quota", "insufficient_quota", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_QUOTA.code());
        assertThat(exchange(429, "rate_limit_error", "rate_limit_error", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_RATE_LIMIT.code());
    }

    @Test
    void authConfigParamAndTimeout() {
        assertThat(exchange(401, "authentication_error", "invalid_api_key", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_AUTH.code());
        assertThat(exchange(403, "permission_error", "permission", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_AUTH.code());
        assertThat(exchange(404, "not_found", "model_not_found", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_CONFIG.code());
        assertThat(exchange(422, "failed_precondition", "model_disabled", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_CONFIG.code());
        assertThat(exchange(501, "not_implemented", "not_implemented", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_CONFIG.code());
        assertThat(exchange(400, "invalid_request_error", "bad_request", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_PARAM.code());
        assertThat(exchange(400, "invalid_request_error", NexusErrorCode.UPSTREAM_CONTEXT_OVERFLOW.code(), 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW.code());
        assertThat(exchange(409, "conflict", "conflict", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_PARAM.code());
        assertThat(exchange(413, "payload_too_large", "too_large", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_PARAM.code());
        assertThat(exchange(504, "timeout", "timeout", 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_TIMEOUT.code());
    }

    @Test
    void internalInvalidResponseAndOther() {
        assertThat(exchange(500, "internal_error", NexusErrorCode.UPSTREAM_INVALID_RESPONSE.code(), 2, 1))
            .isEqualTo(RuntimeErrorCode.MODEL_RESPONSE.code());
        assertThat(exchange(500, "internal_error", "server_error", 2, 1))
            .isEqualTo(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE.code());
    }

    @Test
    void upstreamAndUnavailableRetryThenDependency() {
        assertThat(exchange(502, "upstream_failed", "bad_gateway", 2, 3))
            .isEqualTo(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE.code());
        assertThat(exchange(503, "unavailable", "unavailable", 2, 3))
            .isEqualTo(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE.code());
    }

    private static String exchange(int status, String type, String code, int maxRetries, int times) {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://model");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(ExpectedCount.times(times), requestTo("http://model/v1/embeddings"))
            .andRespond(withStatus(HttpStatusCode.valueOf(status))
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":{\"message\":\"m\",\"type\":\"" + type + "\",\"code\":\"" + code + "\"}}"));
        RuntimeProperties properties = new RuntimeProperties();
        properties.getModel().setMaxRetries(maxRetries);
        properties.getModel().setRetryBackoffMs(0);
        DefaultModelGateway gateway = new DefaultModelGateway(builder.build(), properties, mock(StepEvents.class),
            new TokenMeter(properties));
        BusinessException ex = org.assertj.core.api.Assertions.catchThrowableOfType(
            BusinessException.class, () -> gateway.embed(new EmbeddingsRequest()));
        server.verify();
        assertThat(ex).isNotNull();
        return ex.getErrorCode();
    }
}
