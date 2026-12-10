package com.g2rain.agent.runtime.engine.model;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.progress.StepStage;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceEvent;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.ErrorKind;
import com.g2rain.common.exception.protocol.OpenAiErrorBody;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.dto.EmbeddingsRequest;
import com.g2rain.model.nexus.enums.NexusErrorCode;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatCompletionUsage;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ChatTool;
import com.g2rain.model.nexus.schema.ChatToolCall;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import com.g2rain.model.nexus.vo.EmbeddingsResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * DefaultModelGateway（默认模型网关）：经 {@link RestClient} 把请求 POST 到模型服务。
 * <p>
 * 路径：聊天 {@code /v1/chat/completions}，向量 {@code /v1/embeddings}。
 * 出站时透传当前 Principal 请求头（如租户、TRACE_ID）；连接失败与可立即重试的类别（502、503）按配置重试，
 * 其余按类别抛出模型错误码，nexus 返回 500 不重试。耗尽后抛
 * {@link BusinessException}（{@link RuntimeErrorCode#DEPENDENCY_UNAVAILABLE}）。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DefaultModelGateway implements ModelGateway {

    /**
     * 完整内容输出时序列化请求与响应。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * OpenAI 错误体的 {@code error} 对象键。
     */
    private static final String ERROR = "error";

    /**
     * 错误对象中的 {@code type}。
     */
    private static final String TYPE = "type";

    /**
     * 错误对象中的 {@code code}。
     */
    private static final String CODE = "code";

    /**
     * 错误对象中的 {@code message}。
     */
    private static final String MESSAGE = "message";

    /**
     * 步骤数据与 Trace 中的估算输入 token 字段名。
     */
    private static final String ESTIMATED_INPUT_TOKENS = "estimatedInputTokens";

    /**
     * 指向模型服务的 RestClient（已配 baseUrl 等）。
     */
    private final RestClient modelRestClient;

    /**
     * Runtime 配置；其中 model.maxRetries 控制额外重试次数。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 执行步骤的记录与推送。
     */
    private final StepEvents stepEvents;

    /**
     * token 估算；发请求前给整段请求计数。
     */
    private final TokenMeter tokenMeter;

    /**
     * 调用聊天补全接口，并输出 {@code [Trace][MODEL]} 调用轨迹。
     *
     * <p>每次调用输出一行摘要；命中异常判定（空响应、输出被截断、调用异常）时以 WARN 输出，
     * 并按 {@link Trace#modelPayload()} 决定是否追加完整请求与响应。
     * 摘要与步骤数据都带估算输入 token，与实际 {@code promptTokens} 放在一起。</p>
     *
     * @param use     调用用途
     * @param model   本轮选用的模型名；为空时由模型服务按默认路由
     * @param request 聊天补全请求
     * @return 聊天补全响应
     */
    @Override
    public ChatCompletionResponse chat(ModelUse use, @Nullable String model, ChatCompletionRequest request) {
        long start = System.nanoTime();
        // 模型步骤只显示用途与耗时，不显示模型名与 token 用量
        String stepId = stepEvents.start(StepStage.MODEL, use.message().text());
        // 本轮指定了模型才写入，未指定保持请求原值
        if (Strings.isNotBlank(model)) {
            request.setModel(model.trim());
        }
        // 发请求前估算整个请求（消息 + 工具定义），成功后与实际用量写在同一处
        int estimatedInputTokens = estimatedInputOf(request);
        try {
            // POST /v1/chat/completions
            var rsp = exchange("/v1/chat/completions", request, ChatCompletionResponse.class);
            traceCall(use, request, rsp, elapsedMs(start), estimatedInputTokens);
            stepEvents.recordModel(rsp.getModel());
            stepEvents.done(stepId, null, usageOf(use, rsp, estimatedInputTokens));
            return rsp;
        } catch (RuntimeException ex) {
            traceFailure(use, request, ex, elapsedMs(start));
            stepEvents.fail(stepId, ex);
            throw ex;
        }
    }

    /**
     * 模型步骤的排查信息：用途、实际模型、估算输入 token 与实际 token 明细；只入库，不下发。
     *
     * @param use                  调用用途
     * @param response             模型响应
     * @param estimatedInputTokens 发请求前估算的输入 token
     * @return 排查信息
     */
    private static Map<String, Object> usageOf(ModelUse use, ChatCompletionResponse response,
                                               int estimatedInputTokens) {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("use", use.name());
        if (Strings.isNotBlank(response.getModel())) {
            extra.put("model", response.getModel());
        }
        // 估算值与实际用量放在同一条步骤数据里
        extra.put(ESTIMATED_INPUT_TOKENS, estimatedInputTokens);
        ChatCompletionUsage usage = response.getUsage();
        if (Objects.nonNull(usage)) {
            Optional.ofNullable(usage.getPromptTokens()).ifPresent(v -> extra.put("promptTokens", v));
            Optional.ofNullable(usage.getCompletionTokens()).ifPresent(v -> extra.put("completionTokens", v));
            Optional.ofNullable(usage.getTotalTokens()).ifPresent(v -> extra.put("totalTokens", v));
        }
        return extra;
    }

    /**
     * 估算整个聊天请求的输入 token：消息的正文与工具参数，加上工具定义的紧凑 JSON。
     *
     * @param request 聊天补全请求
     * @return 带余量的估算输入 token
     */
    private int estimatedInputOf(ChatCompletionRequest request) {
        int tokens = 0;
        // 消息只计正文和工具参数
        List<ChatMessage> messages = request.getMessages();
        if (Objects.nonNull(messages)) {
            tokens += tokenMeter.count(messages);
        }
        // 工具定义按紧凑 JSON 计；未声明工具时不加
        List<ChatTool> tools = request.getTools();
        if (Collections.isNotEmpty(tools)) {
            tokens += tokenMeter.count(JSON.obj2str(tools));
        }
        return tokens;
    }

    /**
     * 调用向量化接口。
     *
     * @param request 向量化请求
     * @return 向量化响应
     */
    @Override
    public EmbeddingsResponse embed(EmbeddingsRequest request) {
        // POST /v1/embeddings
        return exchange("/v1/embeddings", request, EmbeddingsResponse.class);
    }

    /**
     * 带重试的 JSON POST，解析响应体；Principal 头由 modelRestClient 上的拦截器透传。
     * <p>
     * 总尝试次数 = 1 + max(0, maxRetries)。
     * 连接失败与可立即重试的类别（502、503）进入下一次；其余按类别抛出模型错误码，nexus 返回 500 不重试；
     * 全部失败后以最后一次访问错误为 cause 抛依赖不可用。
     * </p>
     *
     * @param path         相对路径，如 {@code /v1/chat/completions}
     * @param body         请求体
     * @param responseType 响应类型
     * @param <T>          响应类型参数
     * @return 非空响应体
     */
    private <T> T exchange(String path, Object body, Class<T> responseType) {
        // 记录最后一次可重试失败，耗尽后作为 cause
        RuntimeException lastAccessError = null;
        RuntimeProperties.Model cfg = runtimeProperties.getModel();
        // 至少试 1 次，再加配置的额外重试次数
        for (int i = 0, j = 1 + Math.max(0, cfg.getMaxRetries()); i < j; i++) {
            try {
                // 组装 POST + JSON
                RestClient.RequestBodySpec spec = modelRestClient.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);

                // 发送并反序列化响应
                T response = spec.body(body).retrieve().body(responseType);
                if (Objects.isNull(response)) {
                    // 200 但 body 空：当依赖失败，避免 Loop 拿到 null 继续编
                    throw new BusinessException(
                        RuntimeErrorCode.DEPENDENCY_UNAVAILABLE,
                        "Model Gateway empty body"
                    );
                }
                return response;
            } catch (ResourceAccessException ex) {
                // 网络/连接类失败：记下，后续重试
                lastAccessError = ex;
                log.warn(
                    "Model Nexus {} access failed, will retry ({}/{}): {}",
                    path, i + 1, j - 1, ex.getMessage()
                );
            } catch (RestClientResponseException ex) {
                // 可立即重试的类别（502、503）进入下一次；其余按类别抛出，500 不重试
                ErrorKind kind = OpenAiErrorBody.kindOf(ex.getStatusCode().value(), errorType(ex));
                if (kind.retryable()) {
                    lastAccessError = ex;
                    log.warn(
                        "Model Nexus {} 5xx, will retry ({}/{}): {}",
                        path, i + 1, j - 1, ex.getMessage()
                    );
                    continue;
                }

                throw new BusinessException(modelErrorOf(kind, errorCode(ex)), ex, upstreamMessage(ex));
            }
        }

        // 循环正常结束却无 cause：补一个耗尽说明
        if (Objects.isNull(lastAccessError)) {
            lastAccessError = new IllegalStateException("retries exhausted");
        }

        // 重试耗尽：依赖不可用
        throw new BusinessException(
            RuntimeErrorCode.DEPENDENCY_UNAVAILABLE,
            lastAccessError, "Model Gateway"
        );
    }

    /**
     * 按语义类别映射 runtime 模型错误码。
     *
     * @param kind 由状态码与 {@code type} 反查的类别
     * @param code 错误对象中的 {@code code}；可空
     * @return 模型类错误码
     */
    private static RuntimeErrorCode modelErrorOf(ErrorKind kind, @Nullable String code) {
        return switch (kind) {
            case QUOTA_EXCEEDED -> RuntimeErrorCode.MODEL_QUOTA;
            case UNAUTHENTICATED, PERMISSION_DENIED -> RuntimeErrorCode.MODEL_AUTH;
            case RATE_LIMITED -> RuntimeErrorCode.MODEL_RATE_LIMIT;
            case TIMEOUT -> RuntimeErrorCode.MODEL_TIMEOUT;
            case NOT_FOUND, FAILED_PRECONDITION, UNIMPLEMENTED -> RuntimeErrorCode.MODEL_CONFIG;
            case INVALID_ARGUMENT -> {
                // 上下文过长单独映射，其余 4xx 仍是参数问题
                if (Objects.equals(code, NexusErrorCode.UPSTREAM_CONTEXT_OVERFLOW.code())) {
                    yield RuntimeErrorCode.MODEL_CONTEXT_OVERFLOW;
                }
                yield RuntimeErrorCode.MODEL_PARAM;
            }
            case CONFLICT, PAYLOAD_TOO_LARGE -> RuntimeErrorCode.MODEL_PARAM;
            // runtime 不取消模型调用，出现即视为依赖异常
            case CANCELLED -> RuntimeErrorCode.DEPENDENCY_UNAVAILABLE;
            case INTERNAL -> {
                // 响应不合协议：与 nexus 错误码比较，不写字面量
                if (Objects.equals(code, NexusErrorCode.UPSTREAM_INVALID_RESPONSE.code())) {
                    yield RuntimeErrorCode.MODEL_RESPONSE;
                }
                yield RuntimeErrorCode.DEPENDENCY_UNAVAILABLE;
            }
            // 可立即重试，调用方已处理；写在这里只为 switch 覆盖全部类别
            case UPSTREAM_FAILED, UNAVAILABLE -> RuntimeErrorCode.DEPENDENCY_UNAVAILABLE;
        };
    }

    /**
     * 错误对象中的 {@code type}；没有时为空。
     *
     * @param ex 模型服务的错误响应
     * @return type；可空
     */
    private static @Nullable String errorType(RestClientResponseException ex) {
        Object type = upstreamError(ex).get(TYPE);
        return Objects.isNull(type) ? null : type.toString();
    }

    /**
     * 错误对象中的 {@code code}；没有时为空。
     *
     * @param ex 模型服务的错误响应
     * @return code；可空
     */
    private static @Nullable String errorCode(RestClientResponseException ex) {
        Object code = upstreamError(ex).get(CODE);
        return Objects.isNull(code) ? null : code.toString();
    }

    /**
     * 上游错误原文；没有时用 HTTP 状态描述。
     *
     * @param ex 模型服务的错误响应
     * @return 错误原文
     */
    private static String upstreamMessage(RestClientResponseException ex) {
        Object message = upstreamError(ex).get(MESSAGE);
        return Objects.nonNull(message) ? message.toString() : ex.getStatusText();
    }

    /**
     * 解析 OpenAI 风格错误体的 {@code error} 对象；格式不符返回空 Map。
     *
     * @param ex 模型服务的错误响应
     * @return error 对象
     */
    private static Map<?, ?> upstreamError(RestClientResponseException ex) {
        try {
            Map<?, ?> body = JSON.str2map(ex.getResponseBodyAsString());
            // 响应体空白或非对象时 str2map 为空，按无上游 error 对象处理
            if (Objects.isNull(body)) {
                return Map.of();
            }
            return body.get(ERROR) instanceof Map<?, ?> error ? error : Map.of();
        } catch (RuntimeException _) {
            return Map.of();
        }
    }

    /**
     * 输出一次成功调用的摘要；异常时追加完整内容。
     *
     * @param use                  调用用途
     * @param request              请求
     * @param response             响应
     * @param durationMs           耗时
     * @param estimatedInputTokens 发请求前估算的输入 token
     */
    private static void traceCall(ModelUse use, ChatCompletionRequest request, ChatCompletionResponse response,
                                  long durationMs, int estimatedInputTokens) {
        if (!Trace.enabled(TraceStage.MODEL)) {
            return;
        }

        ChatCompletionChoice choice = Collections.isEmpty(response.getChoices()) ? null : response.getChoices().getFirst();
        ChatMessage message = Objects.isNull(choice) ? null : choice.getMessage();
        String content = Objects.isNull(message) ? null : message.getContent();
        List<ChatToolCall> calls = Objects.isNull(message) || Objects.isNull(message.getToolCalls())
            ? List.of() : message.getToolCalls();
        ChatCompletionUsage usage = response.getUsage();
        Abnormal abnormal = abnormalOf(response);

        TraceEvent event = Trace.at(TraceStage.MODEL, "call")
            .kv("use", use)
            .kv("model", response.getModel())
            .kv("durationMs", durationMs)
            .kv(ESTIMATED_INPUT_TOKENS, estimatedInputTokens)
            .kv("promptTokens", Objects.isNull(usage) ? null : usage.getPromptTokens())
            .kv("completionTokens", Objects.isNull(usage) ? null : usage.getCompletionTokens())
            .kv("finishReason", Objects.isNull(choice) ? null : choice.getFinishReason())
            .kv("contentChars", Objects.isNull(content) ? 0 : content.length())
            .kv("toolCallCount", calls.size())
            .kv("toolNames", calls.stream().map(DefaultModelGateway::toolName).toList());
        if (Objects.isNull(abnormal)) {
            event.info();
        } else {
            event.kv("abnormal", abnormal).warn();
        }

        if (dumps(abnormal)) {
            dump(use, Part.REQUEST, request);
            dump(use, Part.RESPONSE, response);
        }
    }

    /**
     * 输出一次失败调用的摘要；按策略追加完整请求。
     *
     * @param use        调用用途
     * @param request    请求
     * @param ex         调用异常
     * @param durationMs 耗时
     */
    private static void traceFailure(ModelUse use, ChatCompletionRequest request, RuntimeException ex, long durationMs) {
        Trace.at(TraceStage.MODEL, "call_failed")
            .kv("use", use)
            .kv("durationMs", durationMs)
            .kv("error", ex.getClass().getSimpleName() + ": " + ex.getMessage())
            .kv("abnormal", Abnormal.ERROR)
            .warn();
        if (Trace.enabled(TraceStage.MODEL) && dumps(Abnormal.ERROR)) {
            dump(use, Part.REQUEST, request);
        }
    }

    /**
     * 判定响应是否异常。
     * <pre>{@code
     * abnormalOf(无 choices 的响应);           // EMPTY
     * abnormalOf(finish_reason=length 的响应); // LENGTH
     * abnormalOf(有正文的正常响应);            // null
     * }</pre>
     *
     * @param response 模型响应
     * @return 异常类型；正常为 {@code null}
     */
    static @Nullable Abnormal abnormalOf(ChatCompletionResponse response) {
        if (Collections.isEmpty(response.getChoices())) {
            return Abnormal.EMPTY;
        }

        ChatCompletionChoice choice = response.getChoices().getFirst();
        if ("length".equalsIgnoreCase(choice.getFinishReason())) {
            return Abnormal.LENGTH;
        }

        ChatMessage message = choice.getMessage();
        boolean hasContent = Objects.nonNull(message) && Strings.isNotBlank(message.getContent());
        boolean hasToolCalls = Objects.nonNull(message) && Collections.isNotEmpty(message.getToolCalls());
        return hasContent || hasToolCalls ? null : Abnormal.EMPTY;
    }

    /**
     * 按当前输出策略判断是否追加完整内容。
     *
     * @param abnormal 异常类型；正常为 {@code null}
     * @return 需要输出完整内容时返回 {@code true}
     */
    private static boolean dumps(@Nullable Abnormal abnormal) {
        return switch (Trace.modelPayload()) {
            case NONE -> false;
            case ABNORMAL -> Objects.nonNull(abnormal);
            case ALL -> true;
        };
    }

    /**
     * 输出一段完整内容：单行 JSON，按上限截断。
     *
     * @param use  调用用途
     * @param part 请求或响应
     * @param body 请求或响应对象
     */
    private static void dump(ModelUse use, Part part, Object body) {
        Trace.at(TraceStage.MODEL, "payload")
            .kv("use", use)
            .kv("part", part)
            .body(JSON.obj2str(body), Trace.modelMaxChars())
            .info();
    }

    /**
     * 工具调用的函数名。
     *
     * @param call 工具调用
     * @return 函数名；缺失为 {@code null}
     */
    private static @Nullable String toolName(ChatToolCall call) {
        return Objects.isNull(call.getFunction()) ? null : call.getFunction().getName();
    }

    /**
     * 自起点经过的毫秒数。
     *
     * @param startNanos 起点（{@link System#nanoTime()}）
     * @return 毫秒数
     */
    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    /**
     * 完整内容的组成部分。
     */
    private enum Part {

        /**
         * 请求
         */
        REQUEST,

        /**
         * 响应
         */
        RESPONSE
    }

    /**
     * 模型调用的异常类型。
     */
    enum Abnormal {

        /**
         * 没有 choices，或正文为空且没有工具调用
         */
        EMPTY,

        /**
         * 输出达到长度上限被截断
         */
        LENGTH,

        /**
         * 调用抛出异常
         */
        ERROR
    }
}
