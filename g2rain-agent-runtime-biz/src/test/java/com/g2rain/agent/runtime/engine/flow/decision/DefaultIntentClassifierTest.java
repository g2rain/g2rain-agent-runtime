package com.g2rain.agent.runtime.engine.flow.decision;

import com.g2rain.agent.runtime.domain.decision.AgentSelection;
import com.g2rain.agent.runtime.domain.decision.IntentResult;
import com.g2rain.agent.runtime.domain.decision.TurnMode;
import com.g2rain.agent.runtime.domain.decision.TurnScene;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.support.PromptClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultIntentClassifier}：模型答复解析与失败降级。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DefaultIntentClassifierTest {

    private ModelGateway modelGateway;
    private DefaultIntentClassifier classifier;

    @BeforeEach
    void setUp() {
        modelGateway = mock(ModelGateway.class);
        classifier = new DefaultIntentClassifier(modelGateway, new PromptClock(),
            mock(com.g2rain.agent.runtime.engine.media.TurnMediaSupport.class));
    }

    /**
     * 合法结构化答复：返回规范化后的意图结论。
     */
    @Test
    void classify_parsesValidReply() {
        IntentResult parsed = new IntentResult();
        parsed.setMode(TurnMode.START_FRESH);
        parsed.setGoalSummary("查进度");
        parsed.setAgentId(7L);
        when(modelGateway.chatObject(any(), any(), any(), eq(IntentResult.class), anyList())).thenReturn(parsed);

        IntentResult result = classifier.classify(request());

        assertThat(result).isNotNull();
        assertThat(result.getMode()).isEqualTo(TurnMode.START_FRESH);
        assertThat(result.getGoalSummary()).isEqualTo("查进度");
        assertThat(result.getAgentId()).isEqualTo(7L);
    }

    /**
     * 空答复：返回 null。
     */
    @Test
    void classify_emptyReply_returnsNull() {
        when(modelGateway.chatObject(any(), any(), any(), eq(IntentResult.class), anyList())).thenReturn(null);

        assertThat(classifier.classify(request())).isNull();
    }

    /**
     * 无法识别的答复（无 mode）：返回 null。
     */
    @Test
    void classify_unrecognizedReply_returnsNull() {
        when(modelGateway.chatObject(any(), any(), any(), eq(IntentResult.class), anyList())).thenReturn(new IntentResult());

        assertThat(classifier.classify(request())).isNull();
    }

    /**
     * 调用异常（非致命）：返回 null。
     */
    @Test
    void classify_runtimeException_returnsNull() {
        when(modelGateway.chatObject(any(), any(), any(), eq(IntentResult.class), anyList()))
            .thenThrow(new IllegalStateException("boom"));

        assertThat(classifier.classify(request())).isNull();
    }

    private static IntentRequest request() {
        AgentSelection candidate = AgentSelection.of(7L, "助手", "简介");
        return new IntentRequest(TurnScene.FRESH, false, "帮我查一下", null, null,
            List.of(candidate), null, List.of(), List.of(), null, "demo-model", ZoneId.systemDefault(), null);
    }
}
