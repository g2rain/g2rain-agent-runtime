package com.g2rain.agent.runtime.support.token;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ChatToolCall;
import com.g2rain.model.nexus.schema.ChatToolCallFunction;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;

/**
 * token 估算：用 Spring AI 的 {@link JTokkitTokenCountEstimator} 给原文计数，再按配置里的估算余量放大。
 *
 * <p>放大公式是 {@code ceil(估算值 × (1 + estimateMargin))}。余量每次从配置读取，计数结果不缓存，分词器也不随配置切换。
 * 提示词预算和模型调用前的用量估算都走这里。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
@Component
@RequiredArgsConstructor
public class TokenMeter {

    /**
     * 把 JSON 节点收成紧凑字符串。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 运行配置；其中 capacity.estimateMargin 是估算余量。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 分词器：默认 CL100K_BASE，创建后不再更换。
     */
    private final JTokkitTokenCountEstimator estimator = new JTokkitTokenCountEstimator();

    /**
     * 按文本估算 token。
     *
     * <p>空文本为 0。其余先分词，再按估算余量放大。</p>
     *
     * @param text 原文；可空
     * @return 带余量的 token 数
     */
    public int count(@Nullable String text) {
        // 空文本没有 token
        if (Strings.isEmpty(text)) {
            return 0;
        }
        return withMargin(estimator.estimate(text));
    }

    /**
     * 按紧凑 JSON 估算 token。
     *
     * <p>节点先收成不换行的 JSON 文本，再按文本计数。空节点为 0。</p>
     *
     * @param node JSON 节点；可空
     * @return 带余量的 token 数
     */
    public int count(@Nullable JsonNode node) {
        // 空节点没有 token
        if (Objects.isNull(node) || node.isNull() || node.isMissingNode()) {
            return 0;
        }
        // 紧凑 JSON，不保留换行和缩进
        return count(JSON.obj2str(node));
    }

    /**
     * 估算一组模型消息的 token。
     *
     * <p>只加每条消息的正文和工具调用参数，相加后再按估算余量放大一次。空列表为 0。</p>
     *
     * @param messages 模型请求里的消息
     * @return 带余量的 token 数
     */
    public int count(List<ChatMessage> messages) {
        // 没有消息就是 0
        if (Collections.isEmpty(messages)) {
            return 0;
        }
        int raw = 0;
        for (ChatMessage message : messages) {
            // 正文
            raw += rawOf(message.getContent());
            List<ChatToolCall> calls = message.getToolCalls();
            if (Objects.isNull(calls)) {
                continue;
            }
            for (ChatToolCall call : calls) {
                ChatToolCallFunction function = call.getFunction();
                if (Objects.isNull(function)) {
                    continue;
                }
                // 工具调用参数（JSON 字符串）
                raw += rawOf(function.getArguments());
            }
        }
        return withMargin(raw);
    }

    /**
     * 原文的分词数，不放大。空文本为 0。
     *
     * @param text 原文；可空
     * @return 分词器给出的 token 数
     */
    private int rawOf(@Nullable String text) {
        if (Strings.isEmpty(text)) {
            return 0;
        }
        return estimator.estimate(text);
    }

    /**
     * 按估算余量放大。
     *
     * <pre>{@code
     * withMargin(10); // 余量 0.1 时为 11
     * }</pre>
     *
     * @param raw 分词器给出的 token 数
     * @return {@code ceil(raw × (1 + estimateMargin))}
     */
    private int withMargin(int raw) {
        // 余量每次现读，例如 0.1 表示再留一成
        double margin = runtimeProperties.getCapacity().getEstimateMargin();
        return (int) Math.ceil(raw * (1.0d + margin));
    }
}
