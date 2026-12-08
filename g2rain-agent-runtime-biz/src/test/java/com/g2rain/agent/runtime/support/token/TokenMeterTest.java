package com.g2rain.agent.runtime.support.token;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ChatToolCall;
import com.g2rain.model.nexus.schema.ChatToolCallFunction;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import tools.jackson.databind.JsonNode;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TokenMeter}：空文本为 0，其余等于原估算乘余量后向上取整。
 *
 * @author alpha
 * @since 2026/12/8
 */
class TokenMeterTest {

    private final RuntimeProperties properties = new RuntimeProperties();

    private final TokenMeter meter = new TokenMeter(properties);

    private final JTokkitTokenCountEstimator estimator = new JTokkitTokenCountEstimator();

    @Test
    void emptyTextIsZero() {
        assertThat(meter.count("")).isZero();
        assertThat(meter.count((String) null)).isZero();
    }

    @Test
    void countAppliesMarginAndCeil() {
        String text = "list open orders for today";
        int raw = estimator.estimate(text);

        assertThat(raw).isPositive();
        assertThat(meter.count(text)).isEqualTo(padded(raw));
    }

    @Test
    void countsChineseAndEnglish() {
        assertThat(meter.count("查询今天的待处理订单")).isPositive();
        assertThat(meter.count("list open orders")).isPositive();
    }

    @Test
    void jsonNodeUsesCompactText() {
        JsonCodec json = JsonCodecFactory.instance();
        JsonNode node = json.str2node("{\n  \"name\": \"示例\"\n}");
        String compact = json.obj2str(node);

        assertThat(compact).doesNotContain("\n");
        assertThat(meter.count(node)).isEqualTo(meter.count(compact)).isPositive();
        assertThat(meter.count((JsonNode) null)).isZero();
    }

    @Test
    void messagesSumContentAndArguments() {
        ChatMessage message = new ChatMessage();
        message.setContent("hello");
        ChatToolCallFunction function = new ChatToolCallFunction();
        function.setArguments("{\"id\":1}");
        ChatToolCall call = new ChatToolCall();
        call.setFunction(function);
        message.setToolCalls(List.of(call));
        ChatMessage blank = new ChatMessage();
        int raw = estimator.estimate("hello") + estimator.estimate("{\"id\":1}");

        assertThat(meter.count(List.of(message, blank))).isEqualTo(padded(raw));
        assertThat(meter.count(List.of())).isZero();
    }

    private int padded(int raw) {
        return (int) Math.ceil(raw * (1.0d + properties.getCapacity().getEstimateMargin()));
    }
}
