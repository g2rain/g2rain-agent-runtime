package com.g2rain.agent.runtime.support.tool;

import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilityCall;
import com.g2rain.agent.runtime.spi.CapabilityResult;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.ToolKind;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CapabilityCatalog}：登记与按名查找规格。
 *
 * @author alpha
 * @since 2026/12/10
 */
class CapabilityCatalogTest {

    @Test
    void catalog_registersAndLooksUpSpec() {
        Capability capability = capability("builtin_sample_lookup", "示例查询", true, "");
        CapabilityCatalog catalog = new CapabilityCatalog(List.of(capability));

        assertThat(catalog.spec("builtin_sample_lookup")).isEqualTo(capability.spec());
        assertThat(catalog.external("builtin_sample_lookup")).isTrue();
        assertThat(catalog.external("unknown")).isFalse();
        assertThat(catalog.specs()).containsExactly(capability.spec());
        assertThat(catalog.spec("unknown")).isNull();
    }

    /**
     * 说明按注册顺序返回，跳过空说明。
     */
    @Test
    void summaries_keepsOrderAndSkipsBlank() {
        CapabilityCatalog catalog = new CapabilityCatalog(List.of(
            capability("builtin_sample_b", "示例乙", false, "说明乙"),
            capability("builtin_sample_none", "示例空", false, ""),
            capability("builtin_sample_a", "示例甲", false, "说明甲")));

        assertThat(catalog.summaries()).containsExactly("说明乙", "说明甲");
    }

    private static Capability capability(String name, String label, boolean external, String summary) {
        return new Capability() {
            @Override
            public CapabilitySpec spec() {
                return new CapabilitySpec(name, label, "desc",
                    JsonNodeFactory.instance.objectNode(), external, ToolKind.SEARCH, summary, "");
            }

            @Override
            public CapabilityResult call(CapabilityCall call) {
                return CapabilityResult.success("{}");
            }
        };
    }
}
