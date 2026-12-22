package com.g2rain.agent.runtime.engine.flow.decision;

import com.g2rain.agent.runtime.domain.decision.TurnScene;
import com.g2rain.common.json.JsonCodecFactory;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link IntentRequest}：通用能力说明的序列化。
 *
 * @author alpha
 * @since 2026/12/22
 */
class IntentRequestTest {

    /**
     * 有能力时进入上下文 JSON。
     */
    @Test
    void capabilities_present() {
        assertThat(json(List.of("示例能力说明"))).contains("\"capabilities\":[\"示例能力说明\"]");
    }

    /**
     * 没有能力时字段不出现。
     */
    @Test
    void capabilities_emptyOmitted() {
        assertThat(json(List.of())).doesNotContain("capabilities");
    }

    private static String json(List<String> capabilities) {
        return JsonCodecFactory.instance().obj2str(new IntentRequest(TurnScene.FRESH, false, "办一件事", null, null,
            List.of(), null, List.of(), capabilities, null, null, ZoneId.systemDefault(), null));
    }
}
