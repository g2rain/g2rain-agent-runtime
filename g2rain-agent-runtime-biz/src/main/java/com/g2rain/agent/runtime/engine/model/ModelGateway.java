package com.g2rain.agent.runtime.engine.model;


import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.dto.EmbeddingsRequest;
import com.g2rain.model.nexus.dto.ImageGenerationRequest;
import com.g2rain.model.nexus.dto.VideoGenerationRequest;
import com.g2rain.model.nexus.enums.ModelCapability;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import com.g2rain.model.nexus.vo.EmbeddingsResponse;
import com.g2rain.model.nexus.vo.ImageGenerationResponse;
import com.g2rain.model.nexus.vo.VideoGenerationResponse;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * ModelGateway（模型网关）：对大模型服务的统一出站口。
 * <p>
 * 屏蔽具体 HTTP 路径与重试细节，暴露聊天补全、向量化与图片/视频生成。
 * 例：规划/ReAct 调 {@link #chat}；需要向量检索时调 {@link #embed}；生成图片调 {@link #generateImage}。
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
     * 发起一次 Chat Completions 请求；可带能力声明头与估算输入 token。
     *
     * @param use                  调用用途
     * @param model                本轮选用的模型名；可空
     * @param request              聊天补全请求
     * @param estimatedInputTokens 已算好的估算输入 token；可空
     * @param require              所需多模态能力；空列表则不带 {@code X-G2rain-Require}
     * @return 聊天补全响应
     */
    ChatCompletionResponse chat(ModelUse use, @Nullable String model, ChatCompletionRequest request,
                                @Nullable Integer estimatedInputTokens, List<ModelCapability> require);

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
     * 同 {@link #chatObject(ModelUse, String, ChatCompletionRequest, Class)}，可带能力声明头。
     *
     * @param use     调用用途
     * @param model   本轮选用的模型名；可空
     * @param request 已拼好的聊天补全请求
     * @param type    目标类型
     * @param require 所需多模态能力；空列表则不带 {@code X-G2rain-Require}
     * @param <T>     目标类型参数
     * @return 结构化结果；取不到或无法解析时为 {@code null}
     */
    <T> @Nullable T chatObject(ModelUse use, @Nullable String model, ChatCompletionRequest request, Class<T> type,
                               List<ModelCapability> require);

    /**
     * 发起一次 Embeddings 向量化请求。
     *
     * @param request 向量化请求（模型、待嵌入文本等）
     * @return 向量化响应
     */
    EmbeddingsResponse embed(EmbeddingsRequest request);

    /**
     * 文生图：{@code POST /v1/images/generations}；不指定模型时由 nexus 选缺省 IMAGE 模型。
     *
     * @param request 图片生成请求
     * @return 图片生成响应
     */
    ImageGenerationResponse generateImage(ImageGenerationRequest request);

    /**
     * 提交文生视频：{@code POST /v1/videos}；不指定模型时由 nexus 选缺省 VIDEO 模型。
     *
     * @param request 视频生成请求
     * @return 含厂商任务 ID 的响应
     */
    VideoGenerationResponse submitVideo(VideoGenerationRequest request);

    /**
     * 查询视频生成任务：{@code GET /v1/videos/{id}}。
     *
     * @param providerTaskId 厂商任务 ID
     * @return 最新状态（完成时含下载地址）
     */
    VideoGenerationResponse queryVideo(String providerTaskId);
}
