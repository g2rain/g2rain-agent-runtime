package com.g2rain.agent.runtime.engine.state;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link FlushLedger} 登记、差异与提交。
 *
 * @author alpha
 * @since 2026/12/10
 */
class FlushLedgerTest {

    @Test
    void diff_unseededKey_treatsAsEmpty() {
        FlushLedger ledger = new FlushLedger();
        Map<String, String> current = Map.of("a", "1");

        HashDiff diff = ledger.diff("k", current);

        assertThat(diff.put()).isEqualTo(Map.of("a", "1"));
        assertThat(diff.delete()).isEmpty();
    }

    @Test
    void diff_detectsPutsAndDeletes() {
        FlushLedger ledger = new FlushLedger();
        ledger.seedHash("k", Map.of("keep", "1", "gone", "x", "change", "old"));

        HashDiff diff = ledger.diff("k", Map.of("keep", "1", "change", "new", "add", "2"));

        assertThat(diff.put()).containsExactlyInAnyOrderEntriesOf(Map.of("change", "new", "add", "2"));
        assertThat(diff.delete()).containsExactly("gone");
    }

    @Test
    void putDiff_onlyChangedFields() {
        FlushLedger ledger = new FlushLedger();
        ledger.seedHash("k", Map.of("a", "1", "b", "2"));

        assertThat(ledger.putDiff("k", Map.of("a", "1", "b", "3")))
            .isEqualTo(Map.of("b", "3"));
    }

    @Test
    void changed_unseededOrDifferent() {
        FlushLedger ledger = new FlushLedger();
        assertThat(ledger.changed("s", "v")).isTrue();

        ledger.seedString("s", "v");
        assertThat(ledger.changed("s", "v")).isFalse();
        assertThat(ledger.changed("s", "other")).isTrue();
    }

    @Test
    void seedString_nullBecomesEmpty() {
        FlushLedger ledger = new FlushLedger();
        ledger.seedString("s", null);

        assertThat(ledger.stringOf("s")).isEmpty();
        assertThat(ledger.changed("s", "")).isFalse();
    }

    @Test
    void commit_updatesAndRemoves() {
        FlushLedger ledger = new FlushLedger();
        ledger.seedHash("h1", Map.of("a", "1"));
        ledger.seedString("s1", "old");
        ledger.seedHash("gone", Map.of("x", "1"));
        ledger.seedString("goneS", "z");

        LedgerDelta delta = new LedgerDelta();
        Map<String, String> next = new LinkedHashMap<>();
        next.put("a", "2");
        delta.confirmHash("h1", next);
        delta.confirmString("s1", "new");
        delta.remove("gone");
        delta.remove("goneS");
        ledger.commit(delta);

        assertThat(ledger.fields("h1")).isEqualTo(Map.of("a", "2"));
        assertThat(ledger.stringOf("s1")).isEqualTo("new");
        assertThat(ledger.hasHash("gone")).isFalse();
        assertThat(ledger.stringOf("goneS")).isNull();
    }
}
