package com.g2rain.agent.runtime.engine.flow.plan;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.TurnRequest;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SkillSelector} 用例 P7～P9、只有一个技能时同样筛选，以及通用能力说明进入筛选输入。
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
        assertThat(select(new SkillSelector.CandidateSkillsAnswer(List.of(), null)).skills()).isEmpty();
    }

    /** P8：无法解析 → 全量白名单。 */
    @Test
    void p8_unparsed_returnsWhitelist() {
        assertThat(select(null).skills()).isEqualTo(WHITELIST);
    }

    /** P9：缺字段 → 全量白名单。 */
    @Test
    void p9_missingField_returnsWhitelist() {
        assertThat(select(new SkillSelector.CandidateSkillsAnswer(null, null)).skills()).isEqualTo(WHITELIST);
    }

    /** 技能之外还要用通用能力：随候选一起返回。 */
    @Test
    void useCapabilities_keptWithSkills() {
        SkillSelector.Selection selection = select(new SkillSelector.CandidateSkillsAnswer(List.of("a"), true));

        assertThat(selection.skills()).containsExactly(WHITELIST.getFirst());
        assertThat(selection.useCapabilities()).isTrue();
    }

    /** 只有一个技能时也交给模型判断，可以不选。 */
    @Test
    void singleSkill_canBeUnselected() {
        ModelGateway gateway = mock(ModelGateway.class);
        doReturn(new SkillSelector.CandidateSkillsAnswer(List.of(), null)).when(gateway)
            .chatObject(any(), any(), any(), eq(SkillSelector.CandidateSkillsAnswer.class));

        assertThat(select(gateway, new CapabilityCatalog(List.of()), WHITELIST.subList(0, 1)).skills()).isEmpty();
    }

    /** 通用能力说明随技能目录一起交给模型。 */
    @Test
    void capabilities_passedToModel() {
        ModelGateway gateway = mock(ModelGateway.class);
        CapabilityCatalog catalog = mock(CapabilityCatalog.class);
        when(catalog.summaries()).thenReturn(List.of("示例能力说明"));

        select(gateway, catalog);

        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(gateway).chatObject(any(), any(), captor.capture(), eq(SkillSelector.CandidateSkillsAnswer.class));
        assertThat(captor.getValue().getMessages().get(1).getContent())
            .contains("\"capabilities\":[\"示例能力说明\"]");
    }

    private static SkillSelector.Selection select(SkillSelector.@Nullable CandidateSkillsAnswer answer) {
        ModelGateway gateway = mock(ModelGateway.class);
        doReturn(answer).when(gateway).chatObject(any(), any(), any(), eq(SkillSelector.CandidateSkillsAnswer.class));
        return select(gateway, new CapabilityCatalog(List.of()));
    }

    private static SkillSelector.Selection select(ModelGateway gateway, CapabilityCatalog catalog) {
        return select(gateway, catalog, WHITELIST);
    }

    private static SkillSelector.Selection select(ModelGateway gateway, CapabilityCatalog catalog, List<SkillItem> whitelist) {
        SkillSelector selector = new SkillSelector(gateway, new RuntimeProperties(), catalog);
        TurnRequest request = new TurnRequest();
        TurnContext ctx = new TurnContext(request, mock(com.g2rain.agent.runtime.domain.state.TurnScope.class));
        return selector.select(ctx, whitelist, "goal");
    }
}
