package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DataBlock} 按 token 裁最早的条目。
 *
 * @author alpha
 * @since 2026/12/8
 */
class DataBlockTest {

    private final TokenMeter tokenMeter = meter();

    /** 数组删最早一条后 token 下降，并记下证据 id；只剩一条时不再删。 */
    @Test
    void array_trimsOldestByTokens() {
        DataBlock block = new DataBlock("evidence_digest", List.of(
            Map.of("evidenceId", "e1", "v", "a".repeat(80)),
            Map.of("evidenceId", "e2", "v", "b".repeat(80))
        ), 8, false, tokenMeter);
        int before = block.tokens();

        assertThat(block.trimOldest()).isTrue();

        assertThat(block.tokens()).isLessThan(before);
        assertThat(block.omitted()).isEqualTo(1);
        assertThat(block.render()).contains("\"omitted\":1").contains("e1");
        assertThat(block.trimOldest()).isFalse();
    }

    /** 前情块只改说明，不列证据 id。 */
    @Test
    void prior_noteWithoutRefs() {
        DataBlock block = new DataBlock("prior", Map.of("tasks", List.of("old", "new")), 8, true, tokenMeter);

        assertThat(block.trimOldest()).isTrue();

        String text = block.render();
        assertThat(text).contains(ModelHint.PRIOR_OMITTED.text()).doesNotContain("omittedRefs");
    }

    /** 对象按字段顺序裁第一个还能删的数组。 */
    @Test
    void object_trimsFirstArrayField() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("first", List.of("a", "b"));
        payload.put("second", List.of("c", "d"));
        DataBlock block = new DataBlock("shared", payload, 8, false, tokenMeter);

        assertThat(block.trimOldest()).isTrue();

        String text = block.render();
        assertThat(text).contains("\"first\":[\"b\"]").contains("\"second\":[\"c\",\"d\"]");
    }

    private static TokenMeter meter() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getCapacity().setEstimateMargin(0);
        return new TokenMeter(properties);
    }
}
