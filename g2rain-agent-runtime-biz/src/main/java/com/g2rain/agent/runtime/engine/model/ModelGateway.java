package com.g2rain.agent.runtime.engine.model;


import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.dto.EmbeddingsRequest;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import com.g2rain.model.nexus.vo.EmbeddingsResponse;
import com.g2rain.model.nexus.vo.ModelCapabilityVo;
import org.jspecify.annotations.Nullable;

/**
 * ModelGateway（模型网关）：对大模型服务的统一出站口。
 * <p>
 * 屏蔽具体 HTTP 路径与重试细节，只暴露聊天补全与向量化两类能力。
 * 例：规划/ReAct 调 {@link #chat}；需要向量检索时调 {@link #embed}。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
public interface ModelGateway {

    /**
     * 发起一次 Chat Completions 请求，并输出调用轨迹。
     *
     * @param use     调用用途
     * @param model   本轮选用的模型名；为空时由模型服务按默认路由
     * @param request 聊天补全请求（消息、可选 tools 等）
     * @return 聊天补全响应
     */
    ChatCompletionResponse chat(ModelUse use, @Nullable String model, ChatCompletionRequest request);

    /**
     * 发起一次 Chat Completions 请求；可传入已算好的估算输入 token。
     *
     * @param use                  调用用途
     * @param model                本轮选用的模型名；为空时由模型服务按默认路由
     * @param request              聊天补全请求
     * @param estimatedInputTokens 已算好的估算输入 token；为空时由网关自行估算
     * @return 聊天补全响应
     */
    ChatCompletionResponse chat(ModelUse use, @Nullable String model, ChatCompletionRequest request,
                                @Nullable Integer estimatedInputTokens);

    /**
     * 拼好的提示 → chat → 取首条 → 判空 → 抽取 JSON 对象 → 反序列化为指定类型。
     *
     * @param use     调用用途
     * @param model   本轮选用的模型名；可空
     * @param request 已拼好的聊天补全请求
     * @param type    目标类型
     * @param <T>     目标类型参数
     * @return 结构化结果；取不到或无法解析时为 {@code null}
     */
    <T> @Nullable T chatObject(ModelUse use, @Nullable String model, ChatCompletionRequest request, Class<T> type);

    /**
     * 发起一次 Embeddings 向量化请求。
     *
     * @param request 向量化请求（模型、待嵌入文本等）
     * @return 向量化响应
     */
    EmbeddingsResponse embed(EmbeddingsRequest request);

    /**
     * 查询本轮模型容量：调能力接口，按 {@code modelName} 匹配；{@code model} 为空取默认模型。
     * <p>
     * 调用失败或无匹配时返回 {@code null}（失败记 warn），不抛异常。
     * </p>
     *
     * @param model 本轮选用的模型名；为空时取 {@code defaultFlag} 为真的一条
     * @return 匹配到的能力；失败或无匹配为 {@code null}
     */
    @Nullable ModelCapabilityVo capability(@Nullable String model);
}
