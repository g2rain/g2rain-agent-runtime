package com.g2rain.agent.runtime.domain.state;


import org.jspecify.annotations.Nullable;

/**
 * 会话内按模型缓存的容量（来自 nexus 响应头）。
 *
 * <p>现有 {@code RuntimeProperties.Capacity} 是配置缺省（基本类型 + 估算余量），删掉的
 * {@code ModelCapabilityVo} 是能力接口 DTO；响应头字段可空且含 vision / video，故单独用本 record。</p>
 *
 * @param contextWindow 上下文窗口 token 数；头缺失时为 {@code null}
 * @param maxTokens     最大输出 token 数；头缺失时为 {@code null}
 * @param vision        是否支持图片输入；头缺失时为 {@code null}
 * @param video         是否支持视频输入；头缺失时为 {@code null}
 * @author alpha
 * @since 2026/12/17
 */
public record ModelCapacity(@Nullable Integer contextWindow, @Nullable Integer maxTokens,
                            @Nullable Boolean vision, @Nullable Boolean video) {
}
