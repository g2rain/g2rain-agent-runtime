package com.g2rain.agent.runtime.engine.model;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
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
import com.g2rain.model.nexus.dto.ImageGenerationRequest;
import com.g2rain.model.nexus.dto.VideoGenerationRequest;
import com.g2rain.model.nexus.enums.ModelCapability;
import com.g2rain.model.nexus.enums.NexusErrorCode;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatCompletionUsage;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ChatTool;
import com.g2rain.model.nexus.schema.ChatToolCall;
import com.g2rain.model.nexus.support.OpenAiChatClientConverter;
import com.g2rain.model.nexus.support.SupportConstants;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import com.g2rain.model.nexus.vo.EmbeddingsResponse;
import com.g2rain.model.nexus.vo.ImageGenerationResponse;
import com.g2rain.model.nexus.vo.VideoGenerationResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * DefaultModelGateway（默认模型网关）：经 {@link RestClient} 把请求 POST 到模型服务。
 * <p>
 * 路径：聊天 {@code /v1/chat/completions}，向量 {@code /v1/embeddings}。
 * 出站时透传当前 Principal 请求头（如租户、TRACE_ID）；连接失败与可重试的类别（502、503）按配置次数重试，
 * 两次尝试之间退避 {@code retryBackoffMs}，其余按类别抛出模型错误码，nexus 返回 500 不重试。耗尽后抛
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
     * 步骤数据与 Trace 中的估算输入 token 字段名。
     */
    private static final String ESTIMATED_INPUT_TOKENS = "estimatedInputTokens";

    /**
     * usage 附加数据：调用用途。
     */
    private static final String KEY_USE = "use";

    /**
     * usage 附加数据：实际模型名。
     */
    private static final String KEY_MODEL = "model";

    /**
     * usage 附加数据：提示 token。
     */
    private static final String KEY_PROMPT_TOKENS = "promptTokens";

    /**
     * usage 附加数据：补全 token。
     */
    private static final String KEY_COMPLETION_TOKENS = "completionTokens";

    /**
     * usage 附加数据：合计 token。
     */
    private static final String KEY_TOTAL_TOKENS = "totalTokens";

    /**
     * OpenAI 错误体的 {@code error} 对象键。
     */
    private static final String ERROR = "error";

    /**
     * 错误对象中的 {@code type}。
     */
    private static final String TYPE = "type";

    /**
     * Markdown 代码块中的 JSON 片段。可选语言标记，捕获块内正文。
     */
    private static final Pattern JSON_BLOCK = Pattern.compile(
        "```\\s*(?:json)?\\s*([\\s\\S]*?)```",
        Pattern.CASE_INSENSITIVE
    );

    /**
     * JSON 对象/数组起止括号配对。
     */
    private static final Map<Character, Character> JSON_PAIRS = Map.of('{', '}', '[', ']');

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
        return chat(use, model, request, null, List.of());
    }

    /**
     * 发起聊天补全；估算输入 token 可由调用方传入，未传时现场估算。
     *
     * @param use                  调用用途
     * @param model                本轮选用的模型名；可空
     * @param request              聊天补全请求
     * @param estimatedInputTokens 已算好的估算输入 token；可空
     * @return 聊天补全响应
     */
    @Override
    public ChatCompletionResponse chat(ModelUse use, @Nullable String model, ChatCompletionRequest request,
                                       @Nullable Integer estimatedInputTokens) {
        return chat(use, model, request, estimatedInputTokens, List.of());
    }

    /**
     * 发起聊天补全；可带 {@link SupportConstants#HEADER_REQUIRE}。
     *
     * @param use                  调用用途
     * @param model                本轮选用的模型名；可空
     * @param request              聊天补全请求
     * @param estimatedInputTokens 已算好的估算输入 token；可空
     * @param require              所需多模态能力；空列表则不带该头
     * @return 聊天补全响应
     */
    @Override
    public ChatCompletionResponse chat(ModelUse use, @Nullable String model, ChatCompletionRequest request,
                                       @Nullable Integer estimatedInputTokens, List<ModelCapability> require) {
        long start = System.nanoTime();
        // 模型步骤只显示用途与耗时，不显示模型名与 token 用量
        String stepId = stepEvents.start(StepStage.MODEL, use.message().text());
        // 本轮指定了模型才写入，未指定保持请求原值
        boolean modelSpecified = Strings.isNotBlank(model);
        if (modelSpecified) {
            request.setModel(model.trim());
        }
        // 请求未带 temperature 时填配置缺省值；不传 max_tokens / 思考参数
        if (Objects.isNull(request.getTemperature())) {
            request.setTemperature(runtimeProperties.getModel().getTemperature());
        }
        // 调用方已有估算值则复用，否则发请求前估算整个请求（消息 + 工具定义）
        int estimated = Objects.nonNull(estimatedInputTokens) ? estimatedInputTokens : estimatedInputOf(request);
        // 带 Require 时不把本次选中模型记为缺省对话模型
        boolean requireHeader = Collections.isNotEmpty(require);
        try {
            // POST /v1/chat/completions
            ResponseEntity<ChatCompletionResponse> entity =
                exchange("/v1/chat/completions", request, ChatCompletionResponse.class, require, true);
            ChatCompletionResponse rsp = entity.getBody();
            if (Objects.isNull(rsp)) {
                throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "Model Gateway empty body");
            }
            captureCapacity(modelSpecified, requireHeader, entity.getHeaders());
            traceCall(use, request, rsp, elapsedMs(start), estimated);
            stepEvents.recordModel(rsp.getModel());
            stepEvents.done(stepId, null, usageOf(use, rsp, estimated));
            return rsp;
        } catch (RuntimeException ex) {
            if (ex instanceof RestClientResponseException responseEx) {
                captureCapacity(modelSpecified, requireHeader, responseEx.getResponseHeaders());
            } else if (ex instanceof BusinessException business
                && business.getCause() instanceof RestClientResponseException responseEx) {
                captureCapacity(modelSpecified, requireHeader, responseEx.getResponseHeaders());
            }
            traceFailure(use, request, ex, elapsedMs(start));
            stepEvents.fail(stepId, ex);
            throw ex;
        }
    }

    /**
     * 取结构化答复：chat → 首条 → 判空 → 抽 JSON → 反序列化。
     *
     * @param use     调用用途
     * @param model   本轮选用的模型名；可空
     * @param request 已拼好的请求
     * @param type    目标类型
     * @param <T>     目标类型参数
     * @return 结构化结果；取不到为 {@code null}
     */
    @Override
    public <T> @Nullable T chatObject(ModelUse use, @Nullable String model, ChatCompletionRequest request,
                                      Class<T> type) {
        return chatObject(use, model, request, type, List.of());
    }

    /**
     * 取结构化答复，可带能力声明头；其余同 {@link #chatObject(ModelUse, String, ChatCompletionRequest, Class)}。
     *
     * @param use     调用用途
     * @param model   本轮选用的模型名；可空
     * @param request 已拼好的请求
     * @param type    目标类型
     * @param require 所需多模态能力；空列表则不带该头
     * @param <T>     目标类型参数
     * @return 结构化结果；取不到为 {@code null}
     */
    @Override
    public <T> @Nullable T chatObject(ModelUse use, @Nullable String model, ChatCompletionRequest request,
                                      Class<T> type, List<ModelCapability> require) {
        ChatMessage assistant = OpenAiChatClientConverter.firstMessage(chat(use, model, request, null, require));
        String content = Objects.isNull(assistant) ? null : assistant.getContent();
        if (Strings.isBlank(content)) {
            return null;
        }

        try {
            return JSON.str2obj(extractObject(content), type);
        } catch (RuntimeException _) {
            // 抽出的片段不是目标类型的 JSON：视为取不到
            return null;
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
        extra.put(KEY_USE, use.name());
        if (Strings.isNotBlank(response.getModel())) {
            extra.put(KEY_MODEL, response.getModel());
        }
        // 估算值与实际用量放在同一条步骤数据里
        extra.put(ESTIMATED_INPUT_TOKENS, estimatedInputTokens);
        ChatCompletionUsage usage = response.getUsage();
        if (Objects.nonNull(usage)) {
            Optional.ofNullable(usage.getPromptTokens()).ifPresent(v -> extra.put(KEY_PROMPT_TOKENS, v));
            Optional.ofNullable(usage.getCompletionTokens()).ifPresent(v -> extra.put(KEY_COMPLETION_TOKENS, v));
            Optional.ofNullable(usage.getTotalTokens()).ifPresent(v -> extra.put(KEY_TOTAL_TOKENS, v));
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
        EmbeddingsResponse body = exchange("/v1/embeddings", request, EmbeddingsResponse.class, List.of(), true).getBody();
        if (Objects.isNull(body)) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "Model Gateway empty body");
        }
        return body;
    }

    /**
     * 文生图：不指定模型，由 nexus 选缺省 IMAGE。
     *
     * @param request 图片生成请求
     * @return 图片生成响应
     */
    @Override
    public ImageGenerationResponse generateImage(ImageGenerationRequest request) {
        ImageGenerationResponse body =
            exchange("/v1/images/generations", request, ImageGenerationResponse.class, List.of(), false).getBody();
        if (Objects.isNull(body)) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "Model Gateway empty body");
        }
        return body;
    }

    /**
     * 提交文生视频：不指定模型，由 nexus 选缺省 VIDEO。
     *
     * @param request 视频生成请求
     * @return 含厂商任务 ID 的响应
     */
    @Override
    public VideoGenerationResponse submitVideo(VideoGenerationRequest request) {
        VideoGenerationResponse body = exchange("/v1/videos", request, VideoGenerationResponse.class, List.of(), false).getBody();
        if (Objects.isNull(body)) {
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "Model Gateway empty body");
        }
        return body;
    }

    /**
     * 查询视频生成任务：带重试的 {@code GET /v1/videos/{id}}。
     *
     * @param providerTaskId 厂商任务 ID
     * @return 最新状态
     */
    @Override
    public VideoGenerationResponse queryVideo(String providerTaskId) {
        RuntimeException lastAccessError = null;
        RuntimeProperties.Model cfg = runtimeProperties.getModel();
        for (int i = 0, j = 1 + Math.max(0, cfg.getMaxRetries()); i < j; i++) {
            try {
                ResponseEntity<VideoGenerationResponse> entity = modelRestClient.get()
                    .uri("/v1/videos/{id}", providerTaskId)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .toEntity(VideoGenerationResponse.class);
                VideoGenerationResponse body = entity.getBody();
                if (Objects.isNull(body)) {
                    throw new BusinessException(
                        RuntimeErrorCode.DEPENDENCY_UNAVAILABLE,
                        "Model Gateway empty body"
                    );
                }
                return body;
            } catch (ResourceAccessException ex) {
                lastAccessError = ex;
                log.warn(
                    "Model Nexus GET /v1/videos/{} access failed, will retry ({}/{}): {}",
                    providerTaskId, i + 1, j - 1, ex.getMessage()
                );
                backoff(cfg, i, j);
            } catch (RestClientResponseException ex) {
                OpenAiErrorBody.Detail detail = upstreamDetail(ex);
                String type = Objects.isNull(detail) ? null : detail.type().value();
                ErrorKind kind = OpenAiErrorBody.kindOf(ex.getStatusCode().value(), type);
                if (kind.retryable()) {
                    lastAccessError = ex;
                    log.warn(
                        "Model Nexus GET /v1/videos/{} 5xx, will retry ({}/{}): {}",
                        providerTaskId, i + 1, j - 1, ex.getMessage()
                    );
                    backoff(cfg, i, j);
                    continue;
                }
                String code = Objects.isNull(detail) ? null : detail.code();
                String message = Objects.nonNull(detail) && Strings.isNotBlank(detail.message())
                    ? detail.message() : ex.getStatusText();
                throw new BusinessException(modelErrorOf(kind, code), ex, message);
            }
        }
        if (Objects.isNull(lastAccessError)) {
            lastAccessError = new IllegalStateException("retries exhausted");
        }
        throw new BusinessException(
            RuntimeErrorCode.DEPENDENCY_UNAVAILABLE,
            lastAccessError, "Model Gateway"
        );
    }

    /**
     * 从响应头写入会话内模型容量；没有 {@link SupportConstants#HEADER_MODEL} 或未绑定本轮时不写。
     *
     * @param modelSpecified 请求是否指定了模型
     * @param requireHeader  请求是否带了 {@link SupportConstants#HEADER_REQUIRE}
     * @param headers        响应头；可空
     */
    private void captureCapacity(boolean modelSpecified, boolean requireHeader, @Nullable HttpHeaders headers) {
        if (Objects.isNull(headers)) {
            return;
        }
        String modelName = headers.getFirst(SupportConstants.HEADER_MODEL);
        if (Strings.isBlank(modelName)) {
            return;
        }
        String name = modelName.trim();
        ModelCapacity capacity = new ModelCapacity(
            parseInteger(headers.getFirst(SupportConstants.HEADER_CONTEXT_WINDOW)),
            parseInteger(headers.getFirst(SupportConstants.HEADER_MAX_TOKENS)),
            parseBoolean(headers.getFirst(SupportConstants.HEADER_VISION)),
            parseBoolean(headers.getFirst(SupportConstants.HEADER_VIDEO))
        );
        stepEvents.putModelCapacity(name, capacity);
        if (!modelSpecified && !requireHeader) {
            stepEvents.recordDefaultSelectedModel(name);
        }
    }

    /**
     * 解析响应头中的整数；空白或非法为 {@code null}。
     */
    private static @Nullable Integer parseInteger(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException _) {
            return null;
        }
    }

    /**
     * 解析响应头中的布尔值；空白为 {@code null}。
     */
    private static @Nullable Boolean parseBoolean(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }
        return Boolean.valueOf(raw.trim());
    }

    /**
     * 带重试的 JSON POST，解析响应体；Principal 头由 modelRestClient 上的拦截器透传。
     * <p>
     * 总尝试次数 = 1 + max(0, maxRetries)。
     * {@code idempotent=true} 时：连接失败与可重试的类别（502、503）按 {@code retryBackoffMs} 退避后进入下一次；
     * 其余按类别抛出模型错误码，nexus 返回 500 不重试；全部失败后以最后一次访问错误为 cause 抛依赖不可用。
     * {@code idempotent=false}（图片/视频生成）时：仅 {@link ResourceAccessException} 且原因为
     * {@link ConnectException} 或 {@link UnknownHostException} 才重试；
     * 其他访问失败与 502、503 不重试，直接抛 {@link RuntimeErrorCode#DEPENDENCY_UNAVAILABLE}。
     * 连接超时与读超时同为 {@link SocketTimeoutException}，无法区分，所以生成请求遇到超时也不重试。
     * </p>
     *
     * @param path         相对路径，如 {@code /v1/chat/completions}
     * @param body         请求体
     * @param responseType 响应类型
     * @param require      所需多模态能力；空列表则不带 {@link SupportConstants#HEADER_REQUIRE}
     * @param idempotent   请求能否安全重发
     * @param <T>          响应类型参数
     * @return 非空响应体与响应头
     */
    private <T> ResponseEntity<T> exchange(String path, Object body, Class<T> responseType,
                                           List<ModelCapability> require, boolean idempotent) {
        // 记录最后一次可重试失败，耗尽后作为 cause
        RuntimeException lastAccessError = null;
        RuntimeProperties.Model cfg = runtimeProperties.getModel();
        // 至少试 1 次，再加配置的额外重试次数
        for (int i = 0, j = 1 + Math.max(0, cfg.getMaxRetries()); i < j; i++) {
            try {
                // 组装 POST + JSON；有 Require 时写入能力声明头
                RestClient.RequestBodySpec spec = modelRestClient.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);
                if (Collections.isNotEmpty(require)) {
                    spec = spec.header(SupportConstants.HEADER_REQUIRE, ModelCapability.joinRequire(require));
                }

                // 发送并反序列化响应（保留响应头供容量写入）
                ResponseEntity<T> entity = spec.body(body).retrieve().toEntity(responseType);
                if (Objects.isNull(entity.getBody())) {
                    // 200 但 body 空：当依赖失败，避免 Loop 拿到 null 继续编
                    throw new BusinessException(
                        RuntimeErrorCode.DEPENDENCY_UNAVAILABLE,
                        "Model Gateway empty body"
                    );
                }
                return entity;
            } catch (ResourceAccessException ex) {
                // 非幂等：仅建连失败可重试；超时等同 SocketTimeoutException，不重试以免重复生成
                if (!idempotent && !connectFailure(ex)) {
                    throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, ex, "Model Gateway");
                }
                lastAccessError = ex;
                log.warn(
                    "Model Nexus {} access failed, will retry ({}/{}): {}",
                    path, i + 1, j - 1, ex.getMessage()
                );
                backoff(cfg, i, j);
            } catch (RestClientResponseException ex) {
                OpenAiErrorBody.Detail detail = upstreamDetail(ex);
                String type = Objects.isNull(detail) ? null : detail.type().value();
                ErrorKind kind = OpenAiErrorBody.kindOf(ex.getStatusCode().value(), type);
                if (kind.retryable()) {
                    // 非幂等：502/503 上游可能已受理，不重试
                    if (!idempotent) {
                        throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, ex, "Model Gateway");
                    }
                    lastAccessError = ex;
                    log.warn(
                        "Model Nexus {} 5xx, will retry ({}/{}): {}",
                        path, i + 1, j - 1, ex.getMessage()
                    );
                    backoff(cfg, i, j);
                    continue;
                }

                String code = Objects.isNull(detail) ? null : detail.code();
                String message = Objects.nonNull(detail) && Strings.isNotBlank(detail.message())
                    ? detail.message() : ex.getStatusText();
                throw new BusinessException(modelErrorOf(kind, code), ex, message);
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
     * 是否为建连阶段失败（可安全重试非幂等请求）。
     *
     * @param ex 访问异常
     * @return 原因为 {@link ConnectException} 或 {@link UnknownHostException} 时为 {@code true}
     */
    private static boolean connectFailure(ResourceAccessException ex) {
        Throwable cause = ex.getMostSpecificCause();
        return cause instanceof ConnectException || cause instanceof UnknownHostException;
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
            case NOT_FOUND, UNIMPLEMENTED -> RuntimeErrorCode.MODEL_CONFIG;
            case FAILED_PRECONDITION -> {
                // 无看图/看视频模型、输入不支持：单独映射，其余仍按配置问题
                if (Objects.equals(code, NexusErrorCode.MODEL_CAPABILITY_MISSING.code())) {
                    yield RuntimeErrorCode.MEDIA_MODEL_MISSING;
                }
                if (Objects.equals(code, NexusErrorCode.MODEL_INPUT_UNSUPPORTED.code())) {
                    yield RuntimeErrorCode.MODEL_INPUT_UNSUPPORTED;
                }
                yield RuntimeErrorCode.MODEL_CONFIG;
            }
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
            // 调用方已按退避重试；写在这里只为 switch 覆盖全部类别
            case UPSTREAM_FAILED, UNAVAILABLE -> RuntimeErrorCode.DEPENDENCY_UNAVAILABLE;
        };
    }

    /**
     * 解析上游 OpenAI 风格错误体一次；格式不符返回 {@code null}。
     *
     * @param ex 模型服务的错误响应
     * @return 错误详情；可空
     */
    private static OpenAiErrorBody.@Nullable Detail upstreamDetail(RestClientResponseException ex) {
        try {
            JsonNode root = JSON.str2node(ex.getResponseBodyAsString());
            if (Objects.isNull(root) || !(root.get(ERROR) instanceof ObjectNode error)) {
                return null;
            }
            // 协议外的 type 进不了枚举，整段反序列化会失败；换成 server_error 后再解析一次，code 与 message 仍取原文
            if (Objects.isNull(knownType(text(error.get(TYPE))))) {
                error.put(TYPE, OpenAiErrorBody.Type.SERVER.value());
            }
            OpenAiErrorBody body = JSON.convert(root, OpenAiErrorBody.class);
            return Objects.isNull(body) ? null : body.error();
        } catch (RuntimeException _) {
            return null;
        }
    }

    /**
     * 读错误字段的文本。JSON null 或空白视为没有。
     *
     * @param node 字段节点；可空
     * @return 文本；没有时为 {@code null}
     */
    private static @Nullable String text(@Nullable JsonNode node) {
        if (!JSON.hasValue(node)) {
            return null;
        }
        String value = JSON.asString(node);
        return Strings.isBlank(value) ? null : value;
    }

    /**
     * 按协议字符串匹配 {@link OpenAiErrorBody.Type}。
     *
     * @param type OpenAI {@code type}；可空
     * @return 对应枚举；不在枚举里为 {@code null}
     */
    private static OpenAiErrorBody.@Nullable Type knownType(@Nullable String type) {
        if (Objects.isNull(type)) {
            return null;
        }
        for (OpenAiErrorBody.Type value : OpenAiErrorBody.Type.values()) {
            if (value.value().equals(type)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 可重试失败后按配置退避；最后一次尝试不再等待。
     *
     * @param cfg     模型配置
     * @param attempt 从 0 起的当前尝试下标
     * @param total   总尝试次数
     */
    private static void backoff(RuntimeProperties.Model cfg, int attempt, int total) {
        if (attempt + 1 >= total || cfg.getRetryBackoffMs() <= 0) {
            return;
        }

        try {
            Thread.sleep(cfg.getRetryBackoffMs());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, ex, "Model Gateway");
        }
    }

    /**
     * 从模型自由文本中尽量抽出一段 JSON 对象或数组字面量。
     *
     * @param content 可能夹杂说明文字的模型输出；{@code null} 按空串处理
     * @return 抽出的 JSON 片段，或无法定位时的原文
     */
    private static String extractObject(String content) {
        String text = Objects.toString(content, "").trim();
        Matcher matcher = JSON_BLOCK.matcher(text);
        if (matcher.find()) {
            // 命中 Markdown 代码块则改扫块内正文
            text = matcher.group(1).trim();
        }

        String scanText = text;
        int start = IntStream.range(0, text.length())
            .filter(i -> isJsonStart(scanText.charAt(i)))
            .findFirst().orElse(-1);

        // 找不到对象/数组起点则退回原文，不伪造 JSON
        if (start < 0) {
            return text;
        }

        char endChar = JSON_PAIRS.get(text.charAt(start));
        int end = text.lastIndexOf(endChar);
        // 结束符必须在起点之后才截闭区间，否则退回原文
        return end > start ? text.substring(start, end + 1) : text;
    }

    /**
     * 判断字符是否为 JSON 字面量起点（对象或数组左括号）。
     *
     * @param ch 待测字符
     * @return 是 '{' 或 '[' 则为 true
     */
    private static boolean isJsonStart(char ch) {
        return JSON_PAIRS.containsKey(ch);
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
