package com.g2rain.agent.runtime.domain.state.dialogue;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link DialogueSummary} Hash 编解码往返。
 *
 * @author alpha
 * @since 2026/12/10
 */
class DialogueSummaryTest {

    /**
     * toHash → read 往返：正文含引号、换行、书名号时仍还原。
     */
    @Test
    void toHash_read_roundTrip_keepsQuotesNewlinesAndBrackets() {
        DialogueSummary summary = new DialogueSummary("他说\"好\"\n下一行「书名」", 1_700_000_001_000L, "msg-「1」");

        Map<String, String> hash = summary.toHash();
        DialogueSummary loaded = DialogueSummary.read(hash);

        assertThat(hash.get(DialogueSummary.FIELD_TEXT)).startsWith("\"").endsWith("\"");
        assertThat(hash.get(DialogueSummary.FIELD_UNTIL_MS)).isEqualTo("1700000001000");
        assertThat(hash.get(DialogueSummary.FIELD_UNTIL_MESSAGE_ID)).startsWith("\"").endsWith("\"");
        assertThat(loaded).isEqualTo(summary);
    }

    /**
     * 任一字段缺失或无法解码时返回 null。
     */
    @Test
    void read_missingOrInvalid_returnsNull() {
        assertThat(DialogueSummary.read(Map.of())).isNull();
        assertThat(DialogueSummary.read(Map.of(DialogueSummary.FIELD_TEXT, "\"a\"",
            DialogueSummary.FIELD_UNTIL_MS, "1"))).isNull();
        assertThat(DialogueSummary.read(Map.of(DialogueSummary.FIELD_TEXT, "不是JSON",
            DialogueSummary.FIELD_UNTIL_MS, "1",
            DialogueSummary.FIELD_UNTIL_MESSAGE_ID, "\"m\""))).isNull();
    }
}
