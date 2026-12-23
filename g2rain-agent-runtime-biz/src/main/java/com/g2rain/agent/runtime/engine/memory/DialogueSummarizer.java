package com.g2rain.agent.runtime.engine.memory;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.dao.po.ChatConversationPo;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.engine.state.SessionKeys;
import com.g2rain.agent.runtime.engine.state.repo.ConversationRepository;
import com.g2rain.agent.runtime.engine.store.StateStore;
import com.g2rain.agent.runtime.support.FailureCategory;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.agent.runtime.support.RequestLocale;
import com.g2rain.agent.runtime.support.prompt.DialogueSummaryPrompt;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.concurrent.ContextExecutors;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.support.ChatCompletionRequests;
import com.g2rain.model.nexus.support.OpenAiChatClientConverter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 一轮对话落库后异步滚动摘要：未超阈值、模型失败、空摘要或版本冲突都放弃本次，不压缩原文。
 *
 * @author alpha
 * @since 2026/12/8
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DialogueSummarizer {

    /**
     * 摘要成功。
     */
    static final String EVENT_DONE = "dialogue_summarized";

    /**
     * 本次摘要放弃。
     */
    static final String EVENT_SKIP = "dialogue_summary_skipped";

    /**
     * 轨迹：被摘要的轮数。
     */
    static final String KEY_TURNS = "turns";

    /**
     * 轨迹：待摘要原文的 token 数。
     */
    static final String KEY_BEFORE = "before";

    /**
     * 轨迹：新摘要的 token 数。
     */
    static final String KEY_AFTER = "after";

    /**
     * 轨迹：放弃原因。
     */
    static final String KEY_REASON = "reason";

    /**
     * 未超过触发阈值。
     */
    static final String REASON_BELOW = "below_threshold";

    /**
     * 没有完整轮次可摘要。
     */
    static final String REASON_NO_TURN = "no_turn";

    /**
     * 模型调用失败。
     */
    static final String REASON_MODEL = "model_failed";

    /**
     * 模型额度不足。
     */
    static final String REASON_MODEL_QUOTA = "model_quota";

    /**
     * 模型鉴权失败。
     */
    static final String REASON_MODEL_AUTH = "model_auth";

    /**
     * 模型超时。
     */
    static final String REASON_MODEL_TIMEOUT = "model_timeout";

    /**
     * 模型参数/上下文问题。
     */
    static final String REASON_MODEL_PARAM = "model_param";

    /**
     * 模型配置错误。
     */
    static final String REASON_MODEL_CONFIG = "model_config";

    /**
     * 模型限流。
     */
    static final String REASON_MODEL_RATE_LIMIT = "model_rate_limit";

    /**
     * 模型返回无法采用。
     */
    static final String REASON_MODEL_RESPONSE = "model_response";

    /**
     * 摘要为空。
     */
    static final String REASON_EMPTY = "empty";

    /**
     * 摘要超过配置的倍数。
     */
    static final String REASON_TOO_LONG = "too_long";

    /**
     * 乐观锁版本冲突。
     */
    static final String REASON_CONFLICT = "version_conflict";

    /**
     * 保留区交给模型衔接的消息条数。
     */
    private static final int UPCOMING_MESSAGES = 2;

    /**
     * 消息时间的展示格式。
     */
    private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final ModelGateway modelGateway;

    private final ConversationRepository conversations;

    private final StateStore store;

    private final TokenMeter meter;

    private final RuntimeProperties properties;

    private final PromptClock clock;

    /**
     * 落库成功后提交。在请求线程拍下对话与语言，再交给虚拟线程，不阻塞回复。
     *
     * @param scope 本轮视图
     */
    public void submit(TurnScope scope) {
        SummaryJob job = jobOf(scope, RequestLocale.tag());
        ContextExecutors.startVirtual(() -> safe(job));
    }

    /**
     * 按拍下的对话生成摘要。测试直接调用，不经异步执行器。
     *
     * @param job 落库时的对话快照
     */
    public void summarize(SummaryJob job) {
        RuntimeProperties.State state = properties.getState();
        List<DialogueMessage> open = openMessages(job.messages(), job.prior());
        if (meter.count(textOf(open)) <= state.getDialogueSummaryTriggerTokens()) {
            skip(REASON_BELOW);
            return;
        }
        List<Turn> turns = turnsOf(open);
        int keep = state.getDialogueKeepTurns();
        if (turns.size() <= keep) {
            skip(REASON_NO_TURN);
            return;
        }
        List<Turn> covered = turns.subList(0, turns.size() - keep);
        List<Turn> kept = turns.subList(turns.size() - keep, turns.size());
        String records = lines(messagesOf(covered), job.zone());
        String upcoming = lines(upcoming(kept, trailing(open)), job.zone());
        String prior = Objects.isNull(job.prior()) ? "" : job.prior().text();
        int maxTokens = state.getDialogueSummaryMaxTokens();
        ChatMessage assistant;
        try {
            assistant = OpenAiChatClientConverter.firstMessage(modelGateway.chat(ModelUse.DIALOGUE_SUMMARY, job.model(),
                ChatCompletionRequests.of()
                    .system(DialogueSummaryPrompt.SYSTEM.formatted(job.language()))
                    .user(DialogueSummaryPrompt.USER.formatted(prior, records, upcoming, maxTokens))
                    .build()));
        } catch (RuntimeException ex) {
            log.warn("[DialogueSummarizer] model call failed conversationId={}", job.conversationId(), ex);
            skip(reasonOf(ex));
            return;
        }
        if (Objects.isNull(assistant) || Strings.isBlank(assistant.getContent())) {
            skip(REASON_EMPTY);
            return;
        }
        String summary = assistant.getContent().trim();
        int after = meter.count(summary);
        if (after > maxTokens * state.getDialogueSummaryOverflowRatio()) {
            skip(REASON_TOO_LONG);
            return;
        }
        DialogueMessage boundary = covered.getLast().agent();
        if (!write(job, summary, boundary)) {
            skip(REASON_CONFLICT);
            return;
        }
        Trace.at(TraceStage.STATE, EVENT_DONE)
            .kv(KEY_TURNS, covered.size())
            .kv(KEY_BEFORE, meter.count(records))
            .kv(KEY_AFTER, after)
            .info();
    }

    /**
     * 从本轮视图拍下摘要所需的对话。语言由调用方在请求线程取得。
     *
     * @param scope    本轮视图
     * @param language 摘要语言
     * @return 摘要任务
     */
    SummaryJob jobOf(TurnScope scope, String language) {
        String model = null;
        for (DialogueMessage message : scope.allDialogue().reversed()) {
            if (message.getRole() == DialogueRole.USER && Strings.isNotBlank(message.getModel())) {
                model = message.getModel();
                break;
            }
        }
        Long organId = scope.organId();
        return new SummaryJob(Long.toString(organId), scope.conversation().conversationId(), scope.allDialogue(),
            scope.summary().orElse(null), language, model, scope.zone());
    }

    /**
     * 在虚拟线程里跑摘要。失败时记警告，并按实际失败分类放弃，不把异常抛出线程。
     *
     * @param job 落库时的对话快照
     */
    private void safe(SummaryJob job) {
        try {
            summarize(job);
        } catch (RuntimeException ex) {
            log.warn("[DialogueSummarizer] summarize failed conversationId={}", job.conversationId(), ex);
            skip(reasonOf(ex));
        }
    }

    /**
     * 按失败分类给出跳过原因，不再一律 model_failed。
     *
     * @param ex 失败异常
     * @return 跳过原因码
     */
    private static String reasonOf(RuntimeException ex) {
        return switch (FailureCategory.of(ex)) {
            case QUOTA -> REASON_MODEL_QUOTA;
            case AUTH -> REASON_MODEL_AUTH;
            case TIMEOUT -> REASON_MODEL_TIMEOUT;
            case PARAM -> REASON_MODEL_PARAM;
            case CONFIG -> REASON_MODEL_CONFIG;
            case RATE_LIMIT -> REASON_MODEL_RATE_LIMIT;
            case RESPONSE -> REASON_MODEL_RESPONSE;
            default -> REASON_MODEL;
        };
    }

    private boolean write(SummaryJob job, String summary, DialogueMessage boundary) {
        String messageId = boundary.getMessageId();
        if (Strings.isBlank(messageId)) {
            return false;
        }
        ChatConversationPo row = conversations.selectForSummary(job.conversationId());
        if (Objects.isNull(row) || Objects.isNull(row.getVersion())) {
            return false;
        }
        int updated = conversations.updateSummary(job.conversationId(), row.getVersion(), summary, boundary.getCreatedAt(),
            messageId);
        if (updated != 1) {
            return false;
        }
        String key = new SessionKeys(job.organId(), job.conversationId()).state();
        // 三字段一次写入，值按 JSON 编码，与 HashCodec / fence 口径一致
        store.hSet(key, new DialogueSummary(summary, boundary.getCreatedAt(), messageId).toHash());
        return true;
    }

    private static void skip(String reason) {
        Trace.at(TraceStage.STATE, EVENT_SKIP).kv(KEY_REASON, reason).info();
    }

    private static List<DialogueMessage> openMessages(List<DialogueMessage> messages, @Nullable DialogueSummary prior) {
        List<DialogueMessage> open = new ArrayList<>();
        for (DialogueMessage message : messages) {
            // 与 DialogueLog.window 一致：只跳过带 nodeId 的 Agent 中间消息
            if ((message.getRole() == DialogueRole.AGENT && Objects.nonNull(message.getNodeId()))
                || !after(message, prior)) {
                continue;
            }
            open.add(message);
        }
        return open;
    }

    /**
     * 摘要边界之后的消息才进入本轮压缩；无既有摘要则全部算边界之后。
     *
     * @param message 待判断消息
     * @param prior   既有摘要；可空
     * @return 在边界之后为 {@code true}
     */
    private static boolean after(DialogueMessage message, @Nullable DialogueSummary prior) {
        return Objects.isNull(prior) || !prior.covers(message);
    }

    private static List<Turn> turnsOf(List<DialogueMessage> open) {
        List<Turn> turns = new ArrayList<>();
        DialogueMessage user = null;
        for (DialogueMessage message : open) {
            if (message.getRole() == DialogueRole.USER) {
                user = message;
                continue;
            }
            if (message.getRole() == DialogueRole.AGENT && Objects.nonNull(user)) {
                turns.add(new Turn(user, message));
                user = null;
            }
        }
        return turns;
    }

    /**
     * 末尾尚未得到回复的用户消息，留在保留区，不进入摘要。
     */
    private static List<DialogueMessage> trailing(List<DialogueMessage> open) {
        List<DialogueMessage> tail = new ArrayList<>();
        for (DialogueMessage message : open.reversed()) {
            if (message.getRole() == DialogueRole.AGENT && Objects.isNull(message.getNodeId())) {
                break;
            }
            if (message.getRole() == DialogueRole.USER) {
                tail.add(message);
            }
        }
        Collections.reverse(tail);
        return tail;
    }

    private static List<DialogueMessage> upcoming(List<Turn> kept, List<DialogueMessage> trailing) {
        List<DialogueMessage> region = new ArrayList<>();
        region.addAll(messagesOf(kept));
        region.addAll(trailing);
        int end = Math.min(UPCOMING_MESSAGES, region.size());
        return List.copyOf(region.subList(0, end));
    }

    private static List<DialogueMessage> messagesOf(List<Turn> turns) {
        List<DialogueMessage> messages = new ArrayList<>();
        for (Turn turn : turns) {
            messages.add(turn.user());
            messages.add(turn.agent());
        }
        return messages;
    }

    /**
     * 把消息排成带时区时间的行。时区在入队时从本轮拍下，不跟随后台线程的默认时区。
     *
     * @param messages 待写入的消息
     * @param zone     入队时的本轮时区
     * @return 多行文本
     */
    private String lines(List<DialogueMessage> messages, ZoneId zone) {
        StringBuilder text = new StringBuilder();
        ZoneId resolved = clock.zone(zone);
        for (DialogueMessage message : messages) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            String role = Objects.isNull(message.getRole()) ? "" : message.getRole().name();
            String time = TIME.format(Instant.ofEpochMilli(message.getCreatedAt()).atZone(resolved));
            text.append(role).append(' ').append(time).append(' ').append(Objects.toString(message.getText(), ""));
        }
        return text.toString();
    }

    private static String textOf(List<DialogueMessage> messages) {
        StringBuilder text = new StringBuilder();
        for (DialogueMessage message : messages) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append(Objects.toString(message.getText(), ""));
        }
        return text.toString();
    }

    /**
     * 落库当时的对话快照。
     *
     * @param organId        机构 id
     * @param conversationId 会话 id
     * @param messages       当时的全部消息
     * @param prior          已有摘要；可空
     * @param language       摘要语言
     * @param model          对话模型；可空则走默认路由
     * @param zone           入队时的本轮时区
     */
    public record SummaryJob(String organId, String conversationId, List<DialogueMessage> messages,
                             @Nullable DialogueSummary prior, String language, @Nullable String model, ZoneId zone) {

        public SummaryJob {
            messages = List.copyOf(messages);
        }
    }

    /**
     * 一轮：用户消息及其后的最终回复。
     *
     * @param user  用户消息
     * @param agent 最终回复
     */
    private record Turn(DialogueMessage user, DialogueMessage agent) {

    }
}
