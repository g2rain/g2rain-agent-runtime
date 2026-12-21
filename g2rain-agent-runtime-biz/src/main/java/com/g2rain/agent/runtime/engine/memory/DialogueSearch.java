package com.g2rain.agent.runtime.engine.memory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.ChatMessageDao;
import com.g2rain.agent.runtime.dao.po.DialogueHit;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueScope;
import com.g2rain.agent.runtime.engine.flow.react.ReactProjection;
import com.g2rain.agent.runtime.engine.state.StateCodec;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 按关键词检索历史对话。关键词要全部命中，每个至少两个字。
 *
 * @author alpha
 * @since 2026/12/8
 */
@Component
@RequiredArgsConstructor
public class DialogueSearch {

    /**
     * 页码从 1 开始。
     */
    private static final int FIRST_PAGE = 1;

    /**
     * 日期参数格式。
     */
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;

    /**
     * 结果里的时间格式。
     */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final ChatMessageDao chatMessageDao;

    private final RuntimeProperties properties;

    private final PromptClock clock;

    /**
     * 检索一页历史消息。参数不合法时拒绝。
     *
     * @param keywords       空格分隔的关键词，需全部命中
     * @param scope          {@code CONVERSATION} 或 {@code MINE}；空白为本会话
     * @param since          起始日期 {@code yyyy-MM-dd}；可空
     * @param until          结束日期 {@code yyyy-MM-dd}（含）；可空
     * @param page           页码，从 1 开始；可空按 1
     * @param organId        当前机构
     * @param userId         当前用户
     * @param conversationId 当前会话
     * @param zone           本轮时区，日期边界按此时区换算
     * @return 本页命中与说明
     */
    public View search(String keywords, @Nullable String scope, @Nullable String since, @Nullable String until,
                           @Nullable Integer page, @Nullable Long organId, @Nullable Long userId, String conversationId,
                           ZoneId zone) {
        List<String> words = wordsOf(keywords);
        DialogueScope parsed = DialogueScope.parse(scope);
        int pageNo = Objects.isNull(page) ? FIRST_PAGE : page;
        Long sinceMs = millis(since, false, zone);
        Long untilMs = millis(until, true, zone);
        boolean badSince = Objects.isNull(sinceMs) && Strings.isNotBlank(since);
        boolean badUntil = Objects.isNull(untilMs) && Strings.isNotBlank(until);
        boolean reversed = Objects.nonNull(sinceMs) && Objects.nonNull(untilMs) && sinceMs > untilMs;
        boolean badDate = badSince || badUntil || reversed;
        if (words.isEmpty() || Objects.isNull(parsed) || pageNo < FIRST_PAGE || badDate
            || Objects.isNull(organId) || Objects.isNull(userId)) {
            throw rejected();
        }
        int pageSize = properties.getState().getDialogueSearchPageSize();
        boolean mine = parsed == DialogueScope.MINE;
        List<DialogueHit> hits = chatMessageDao.searchDialogue(organId, mine ? null : conversationId, mine ? userId : null,
            booleanQuery(words), sinceMs, untilMs, (pageNo - FIRST_PAGE) * pageSize, pageSize + 1);
        boolean more = hits.size() > pageSize;
        int shown = more ? pageSize : hits.size();
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < shown; i++) {
            items.add(item(hits.get(i), words, zone));
        }
        return new View(pageNo, parsed, more, items, ModelHint.DIALOGUE_RECALL_NOTE.text());
    }

    /**
     * 拼 BOOLEAN MODE 查询串。关键词中的双引号已去掉。
     *
     * @param words 关键词
     * @return {@code +"甲" +"乙"}
     */
    static String booleanQuery(List<String> words) {
        return words.stream().map(word -> "+\"" + word + "\"").collect(Collectors.joining(" "));
    }

    private List<String> wordsOf(@Nullable String keywords) {
        if (Strings.isBlank(keywords)) {
            return List.of();
        }
        int minChars = properties.getState().getDialogueSearchMinKeywordChars();
        String[] parts = keywords.trim().split("\\s+");
        List<String> words = new ArrayList<>();
        for (String part : parts) {
            String word = part.replace("\"", "");
            if (word.length() < minChars) {
                return List.of();
            }
            words.add(word);
        }
        return words;
    }

    /**
     * 把日期按本轮时区换成毫秒。
     *
     * @param day      日期文本；可空
     * @param endOfDay 是否取当天结束
     * @param zone     本轮时区
     * @return 解析成功的毫秒；参数为空时为 {@code null}；格式不对时返回空标记，由调用方拒绝
     */
    private @Nullable Long millis(@Nullable String day, boolean endOfDay, ZoneId zone) {
        if (Strings.isBlank(day)) {
            return null;
        }
        try {
            LocalDate date = LocalDate.parse(day.trim(), DAY);
            ZoneId resolved = clock.zone(zone);
            if (!endOfDay) {
                return date.atStartOfDay(resolved).toInstant().toEpochMilli();
            }
            return date.plusDays(1).atStartOfDay(resolved).toInstant().toEpochMilli() - 1;
        } catch (DateTimeParseException _) {
            return null;
        }
    }

    private Item item(DialogueHit hit, List<String> words, ZoneId zone) {
        String content = Objects.toString(hit.getContent(), "");
        String time = TIME.format(Instant.ofEpochMilli(Objects.requireNonNullElse(hit.getCreatedAtMs(), 0L))
            .atZone(clock.zone(zone)));
        return new Item(hit.getMessageId(), hit.getConversationId(), hit.getTitle(), hit.getRole(), time,
            snippet(content, words, properties.getState().getDialogueSearchSnippetChars()),
            ReactProjection.FileView.listOf(StateCodec.attachments(hit.getAttachments())));
    }

    static String snippet(String content, List<String> words, int chars) {
        if (chars <= 0 || content.length() <= chars) {
            return content;
        }
        int at = -1;
        int hit = 0;
        for (String word : words) {
            int found = content.indexOf(word);
            if (found >= 0 && (at < 0 || found < at)) {
                at = found;
                hit = word.length();
            }
        }
        if (at < 0) {
            return content.substring(0, chars);
        }
        int start = Math.max(0, at - Math.max(0, chars - hit) / 2);
        int end = Math.min(content.length(), start + chars);
        start = Math.max(0, end - chars);
        return content.substring(start, end);
    }

    private static ToolRejectedException rejected() {
        return new ToolRejectedException(RuntimeErrorCode.DIALOGUE_SEARCH_INVALID, ModelHint.NEXT_DIALOGUE_SEARCH.text());
    }

    /**
     * 一页检索结果。
     *
     * @param page  页码
     * @param scope 解析后的检索范围
     * @param more  是否还有下一页
     * @param items 本页命中
     * @param note  给模型的使用说明
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record View(int page, DialogueScope scope, boolean more, List<Item> items, String note) {

        public View {
            items = List.copyOf(items);
        }
    }

    /**
     * 一条命中。
     *
     * @param messageId      消息 id
     * @param conversationId 会话 id
     * @param title          会话标题；可空
     * @param role           发言角色
     * @param time           消息时间
     * @param snippet        关键词附近的摘录
     * @param files          消息上带 fileId 的附件；没有时不出现
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(String messageId, String conversationId, @Nullable String title, String role, String time,
                       String snippet, @Nullable List<ReactProjection.FileView> files) {

    }
}
