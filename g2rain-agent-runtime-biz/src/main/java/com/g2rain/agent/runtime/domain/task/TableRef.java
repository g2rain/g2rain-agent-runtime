package com.g2rain.agent.runtime.domain.task;

import org.jspecify.annotations.Nullable;

/**
 * 节点结论引用的一张表：证据、路径与标题。
 *
 * <p>路径空白表示整份报文。渲染时从完整证据取数，不把行数据放进结论正文。</p>
 *
 * @param evidenceId 证据 id
 * @param path       报文体路径；空白表示整份报文
 * @param title      表格标题；可空
 * @author alpha
 * @since 2026/12/8
 */
public record TableRef(String evidenceId, @Nullable String path, @Nullable String title) {

}
