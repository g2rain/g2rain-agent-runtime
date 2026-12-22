package com.g2rain.agent.runtime.domain.task;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 节点结论引用的一张表：证据、路径、标题与要显示的列。
 *
 * <p>路径空白表示整份报文。渲染时从完整证据取数，不把行数据放进结论正文。</p>
 *
 * @param evidenceId 证据 id
 * @param path       报文体路径；空白表示整份报文
 * @param title      表格标题；可空
 * @param columns    要显示的列，按显示顺序
 * @author alpha
 * @since 2026/12/8
 */
public record TableRef(String evidenceId, @Nullable String path, @Nullable String title, List<Column> columns) {

    public TableRef {
        columns = List.copyOf(Objects.requireNonNullElse(columns, List.of()));
    }

    /**
     * 一列：取哪个字段、显示什么列名。
     *
     * @param field 字段名
     * @param title 给用户看的列名；空白时用字段名
     */
    public record Column(String field, @Nullable String title) {

    }
}
