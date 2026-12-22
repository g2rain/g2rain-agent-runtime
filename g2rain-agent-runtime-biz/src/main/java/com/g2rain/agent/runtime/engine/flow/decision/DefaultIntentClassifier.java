package com.g2rain.agent.runtime.engine.flow.decision;


import com.g2rain.agent.runtime.domain.decision.IntentResult;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.FailureCategory;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.agent.runtime.support.prompt.IntentPrompt;
import com.g2rain.agent.runtime.support.RequestLocale;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.enums.ModelCapability;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.support.ChatCompletionRequests;
import com.g2rain.model.nexus.support.ChatMessages;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 使用一次模型调用生成意图结论的分类器。
 *
 * <p>system 为 {@link IntentPrompt#SYSTEM}，user 由 {@link IntentPrompt#USER} 填入场景、上下文 JSON 与用户原文。
 * 无响应、无法解析或调用异常时记录原因并返回 {@code null}，由调度器按场景兜底。</p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Slf4j
@Component
@RequiredArgsConstructor
public final class DefaultIntentClassifier implements IntentClassifier {

    /**
     * 将请求序列化为模型输入并解析结构化输出。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 发起本轮意图分类的 chat 调用。
     */
    private final ModelGateway modelGateway;

    /**
     * 当前日期，写入 system 提示词。
     */
    private final PromptClock promptClock;

    /**
     * 形态 A 时给用户消息带上本轮图片/视频。
     */
    private final TurnMediaSupport turnMedia;

    /**
     * 完成一次意图分类。
     *
     * <p>按“渲染提示词、调用模型取结构化答复、候选校验”的顺序处理；模型无响应、
     * 输出无法识别或调用异常时记录原因并返回 {@code null}。</p>
     *
     * @param request 本轮分类输入
     * @return 规范化后的意图结论；失败返回 {@code null}
     */
    @Override
    public @Nullable IntentResult classify(IntentRequest request) {
        try {
            String userText = userText(request);
            IntentResult parsed = ask(request, userText);
            if (Objects.isNull(parsed) || Objects.isNull(parsed.getMode())) {
                log.warn("[IntentClassifier] unrecognized reply, scene={}", request.scene());
                return null;
            }

            return parsed.complete(request.agentCandidates());
        } catch (RuntimeException ex) {
            // 模型额度、密钥、无看图模型等致命失败不降级，交给收口按分类回复
            FailureCategory.throwIfFatal(ex);
            log.warn("[IntentClassifier] classify failed, scene={}", request.scene(), ex);
            return null;
        }
    }

    /**
     * 调一次意图模型。对话模型不支持内容块时本轮改形态 B，去掉内容块再试一次。
     *
     * @param request  分类输入
     * @param userText 拼过附件描述的用户文本
     * @return 结构化结果；取不到为 {@code null}
     */
    private @Nullable IntentResult ask(IntentRequest request, String userText) {
        try {
            return modelGateway.chatObject(ModelUse.INTENT, request.model(), completion(request, userText),
                IntentResult.class, requiredCapabilities(request));
        } catch (BusinessException ex) {
            TurnScope turn = request.turn();
            // 不是输入不支持，或已经是形态 B：交给外层
            if (!Objects.equals(ex.getErrorCode(), RuntimeErrorCode.MODEL_INPUT_UNSUPPORTED.code())
                || Objects.isNull(turn) || turn.mediaFormB()) {
                throw ex;
            }
            // 本轮改为只用描述，下一次组装不再带内容块
            turn.markMediaFormB();
            return modelGateway.chatObject(ModelUse.INTENT, request.model(), completion(request, userText),
                IntentResult.class, requiredCapabilities(request));
        }
    }

    /**
     * 本次意图调用需声明的多模态能力；没有本轮视图时不声明。
     *
     * @param request 分类输入
     * @return 能力列表
     */
    private static List<ModelCapability> requiredCapabilities(IntentRequest request) {
        TurnScope turn = request.turn();
        if (Objects.isNull(turn)) {
            return List.of();
        }
        return TurnMediaSupport.requiredCapabilities(turn, request.model());
    }

    /**
     * 拼意图请求。形态 A 的用户消息带媒体块，不另加 Require 头。
     *
     * @param request  分类输入
     * @param userText 用户文本
     * @return 聊天补全请求
     */
    private ChatCompletionRequest completion(IntentRequest request, String userText) {
        String user = IntentPrompt.USER.formatted(
            request.scene().name(), JSON.obj2str(request), promptClock.now(request.zone()), userText
        );
        ChatMessage userMessage = Objects.isNull(request.turn())
            ? ChatMessages.user(user)
            : turnMedia.userMessageWithOptionalMedia(user, request.turn(), request.model());
        return ChatCompletionRequests.of()
            .system(IntentPrompt.SYSTEM.formatted(RequestLocale.tag(), promptClock.today(request.zone())))
            .message(userMessage)
            .build();
    }

    /**
     * 有本轮视图时拼上附件描述，否则用请求里的原文。
     *
     * @param request 分类输入
     * @return 给模型的用户文本
     */
    private static String userText(IntentRequest request) {
        TurnScope turn = request.turn();
        if (Objects.nonNull(turn)) {
            // 视图给出拼接结果就用它；测试桩返回空时退回原文
            return turn.userInputWithAttachments(request.userInput());
        }
        return Objects.toString(request.userInput(), "");
    }
}
