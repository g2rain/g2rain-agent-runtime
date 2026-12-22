package com.g2rain.agent.runtime.support.tool;

import com.g2rain.agent.runtime.spi.Capability;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 能力说明目录：按工具名查 {@link CapabilitySpec}。
 *
 * <p>只持有说明、不持有回调，供证据投影与提示词组装使用。与 {@link CapabilityRegistry} 拆开：
 * 回调装饰依赖 {@code EvidenceReader}，而 {@code EvidenceReader} 又要按名查规格；
 * 目录只依赖能力插件列表，不依赖读取器，从而断开循环依赖。名称校验由注册表负责。
 * 与注册表从同一份 {@link Capability} 列表构造，能力只声明一次。</p>
 *
 * <pre>{@code
 * CapabilitySpec spec = catalog.spec("builtin_web_fetch");
 * boolean external = catalog.external("builtin_web_fetch");
 * }</pre>
 *
 * @author alpha
 * @since 2026/11/30
 */
public final class CapabilityCatalog {

    /**
     * 工具名 → 能力说明，按注册顺序。
     */
    private final Map<String, CapabilitySpec> specs;

    /**
     * 收集全部能力的说明。
     *
     * @param capabilities 能力实现；可为空列表
     */
    public CapabilityCatalog(List<Capability> capabilities) {
        Map<String, CapabilitySpec> byName = new LinkedHashMap<>();
        for (Capability capability : capabilities) {
            CapabilitySpec spec = capability.spec();
            byName.putIfAbsent(spec.name(), spec);
        }

        this.specs = Collections.unmodifiableMap(byName);
    }

    /**
     * 按工具名查能力说明。
     *
     * @param toolName 工具名
     * @return 能力说明；不是能力工具时为 {@code null}
     */
    public @Nullable CapabilitySpec spec(String toolName) {
        return specs.get(toolName);
    }

    /**
     * 是否为结果属于外部内容的能力工具。
     *
     * @param toolName 工具名
     * @return 外部内容为 {@code true}；不是能力工具时为 {@code false}
     */
    public boolean external(String toolName) {
        CapabilitySpec spec = specs.get(toolName);
        return Objects.nonNull(spec) && spec.external();
    }

    /**
     * 全部能力说明。
     *
     * @return 能力说明列表；没有能力时为空列表
     */
    public List<CapabilitySpec> specs() {
        return List.copyOf(specs.values());
    }

    /**
     * 全部能力的一句话说明，供意图分类与规划介绍通用能力；说明为空的能力不介绍。
     *
     * <pre>{@code
     * catalog.summaries();   // ["搜索公开网页，获取最新的公开资料"]
     * }</pre>
     *
     * @return 按注册顺序的说明列表；没有时为空列表
     */
    public List<String> summaries() {
        return specs.values().stream()
            .map(CapabilitySpec::summary)
            .filter(Strings::isNotBlank)
            .toList();
    }
}
