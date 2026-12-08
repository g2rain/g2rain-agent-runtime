package com.g2rain.agent.runtime.engine.flow.finalize;

import java.util.List;

/**
 * 表格附件正文：列名、单元格文本与截断前的真实行数。
 *
 * @param columns 列名，按各字段首次出现的顺序
 * @param rows    单元格文本；嵌套值为紧凑 JSON
 * @param total   截断前的行数
 * @author alpha
 * @since 2026/12/8
 */
public record TableContent(List<String> columns, List<List<String>> rows, int total) {

}
