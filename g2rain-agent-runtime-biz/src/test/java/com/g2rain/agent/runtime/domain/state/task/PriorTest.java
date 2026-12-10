package com.g2rain.agent.runtime.domain.state.task;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link Prior#latest(String)}：按 seenAt 取最近提及，不依赖迭代顺序。
 *
 * @author alpha
 * @since 2026/12/10
 */
class PriorTest {

    /**
     * 多类型并存时，只在指定类型内比较。
     */
    @Test
    void latest_picksWithinType() {
        LinkedHashMap<String, EntityEntry> entities = new LinkedHashMap<>();
        entities.put("article:1", entry("文1", 100L));
        entities.put("space:9", entry("空间", 300L));
        entities.put("article:2", entry("文2", 200L));
        Prior prior = new Prior(List.of(), entities, List.of());

        assertThat(prior.latest("article")).get().extracting(Map.Entry::getKey).isEqualTo("article:2");
        assertThat(prior.latest("space")).get().extracting(Map.Entry::getKey).isEqualTo("space:9");
        assertThat(prior.latest("missing")).isEmpty();
    }

    /**
     * 同类多实体：取 seenAt 最大者，即使插入顺序相反。
     */
    @Test
    void latest_sameType_picksMaxSeenAt() {
        LinkedHashMap<String, EntityEntry> entities = new LinkedHashMap<>();
        entities.put("article:2", entry("新", 200L));
        entities.put("article:1", entry("旧", 100L));
        Prior prior = new Prior(List.of(), entities, List.of());

        assertThat(prior.latest("article")).get()
            .satisfies(e -> {
                assertThat(e.getKey()).isEqualTo("article:2");
                assertThat(e.getValue().displayName()).isEqualTo("新");
            });
    }

    /**
     * seenAt 相同时按键比较，结果确定。
     */
    @Test
    void latest_sameSeenAt_picksLargerKey() {
        LinkedHashMap<String, EntityEntry> entities = new LinkedHashMap<>();
        entities.put("article:a", entry("A", 100L));
        entities.put("article:b", entry("B", 100L));
        Prior prior = new Prior(List.of(), entities, List.of());

        assertThat(prior.latest("article")).get().extracting(Map.Entry::getKey).isEqualTo("article:b");
    }

    private static EntityEntry entry(String displayName, long seenAt) {
        return new EntityEntry(displayName, JsonNodeFactory.instance.objectNode(), null, null, seenAt, 1);
    }
}
