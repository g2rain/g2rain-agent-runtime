package com.g2rain.agent.runtime.engine.flow.plan;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/**
 * {@link SkillSelector} 用例 P7～P9。
 *
 * @author alpha
 * @since 2026/11/22
 */
class SkillSelectorTest {

    private static final List<SkillItem> WHITELIST = List.of(
        new SkillItem("a", "A"),
        new SkillItem("b", "B")
    );

    /** P7：明确空数组 → 空列表。 */
    @Test
    void p7_emptyArray_returnsEmpty() {
        assertThat(select(new SkillSelector.CandidateSkillsAnswer(List.of()))).isEmpty();
    }

    /** P8：无法解析 → 全量白名单。 */
    @Test
    void p8_unparsed_returnsWhitelist() {
        assertThat(select(null)).isEqualTo(WHITELIST);
    }

    /** P9：缺字段 → 全量白名单。 */
    @Test
    void p9_missingField_returnsWhitelist() {
        assertThat(select(new SkillSelector.CandidateSkillsAnswer(null))).isEqualTo(WHITELIST);
    }

    private static List<SkillItem> select(SkillSelector.@Nullable CandidateSkillsAnswer answer) {
        ModelGateway gateway = mock(ModelGateway.class);
        doReturn(answer).when(gateway).chatObject(any(), any(), any(), eq(SkillSelector.CandidateSkillsAnswer.class));
        SkillSelector selector = new SkillSelector(gateway, new RuntimeProperties());
        TurnRequest request = new TurnRequest();
        TurnContext ctx = new TurnContext(request, mock(com.g2rain.agent.runtime.domain.state.TurnScope.class));
        return selector.select(ctx, WHITELIST, "goal");
    }
}
