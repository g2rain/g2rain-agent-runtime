package com.g2rain.agent.runtime.engine.tools;

import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.spec.SourceType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link OutputContractValidator} 产出来源校验测试。
 *
 * @author alpha
 * @since 2026/11/16
 */
class OutputContractValidatorTest {

    private static final String OUTPUT_KEY = "article_id";

    private static final String VALUE = "42";

    private final OutputContractValidator validator = new OutputContractValidator();

    @Test
    void requireAcceptedSource_shouldRejectContractSourceWhenOutputsUndeclared() {
        Source source = new Source(SourceType.CONTRACT, "contract", "");

        ToolRejectedException ex = assertThrows(ToolRejectedException.class,
            () -> validator.requireAcceptedSource(new SkillContract(), OUTPUT_KEY, source, VALUE));

        assertEquals(ModelHint.OUTPUT_CONTRACT_UNDECLARED.text("key", OUTPUT_KEY), ex.getIndexArgs()[0]);
        assertEquals(ModelHint.NEXT_OUTPUT_SOURCE_TYPE.text("types", undeclaredTypes()), ex.next());
    }

    @Test
    void requireAcceptedSource_shouldRejectDisallowedSourceType() {
        SkillContract contract = contract(false, List.of(SourceType.EVIDENCE));
        Source source = new Source(SourceType.USER, "m1", "");

        ToolRejectedException ex = assertThrows(ToolRejectedException.class,
            () -> validator.requireAcceptedSource(contract, OUTPUT_KEY, source, VALUE));

        assertEquals(ModelHint.OUTPUT_SOURCE_TYPE_REJECTED.text("key", OUTPUT_KEY, "type", "USER"), ex.getIndexArgs()[0]);
        assertEquals(ModelHint.NEXT_WITH_OPTIONAL.text("next",
            ModelHint.NEXT_OUTPUT_SOURCE_TYPE.text("types", SourceType.EVIDENCE.name()),
            "optional", ModelHint.NEXT_OUTPUT_OPTIONAL.text()), ex.next());
    }

    @Test
    void requireAcceptedSource_shouldRejectConstantMismatch() {
        OutputSpec spec = new OutputSpec();
        spec.setConstant(JsonNodeFactory.instance.stringNode("expected"));
        SkillContract contract = new SkillContract();
        contract.getOutputs().put(OUTPUT_KEY, spec);
        Source source = new Source(SourceType.CONTRACT, "contract", "");

        ToolRejectedException ex = assertThrows(ToolRejectedException.class,
            () -> validator.requireAcceptedSource(contract, OUTPUT_KEY, source, VALUE));

        assertEquals(ModelHint.OUTPUT_CONST_MISMATCH.text("key", OUTPUT_KEY), ex.getIndexArgs()[0]);
        assertEquals(ModelHint.NEXT_OUTPUT_CONST.text(), ex.next());
    }

    @Test
    void requireAcceptedSource_shouldLeaveEvidenceSourceToVerifierWhenOutputsUndeclared() {
        Source source = new Source(SourceType.EVIDENCE, "ev-1", "data.id");

        assertDoesNotThrow(() -> validator.requireAcceptedSource(new SkillContract(), OUTPUT_KEY, source, VALUE));
    }

    private static SkillContract contract(boolean required, List<SourceType> sources) {
        OutputSpec spec = new OutputSpec();
        spec.setRequired(required);
        spec.setSources(sources);
        SkillContract contract = new SkillContract();
        contract.getOutputs().put(OUTPUT_KEY, spec);
        return contract;
    }

    private static String undeclaredTypes() {
        return Arrays.stream(SourceType.values())
            .filter(type -> type != SourceType.MODEL && type != SourceType.CONTRACT)
            .map(Enum::name)
            .collect(Collectors.joining("、"));
    }
}
