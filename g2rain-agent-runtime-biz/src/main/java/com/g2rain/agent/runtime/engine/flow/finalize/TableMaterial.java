package com.g2rain.agent.runtime.engine.flow.finalize;

import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 从证据报文取出可制成表格的数组或对象，按指定的列取出单元格。
 *
 * @author alpha
 * @since 2026/12/8
 */
public final class TableMaterial {

    /**
     * 数组里的标量行使用的字段名。
     */
    private static final String SCALAR_FIELD = "value";

    /**
     * 报文编解码。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 表格附件正文：列名、单元格文本与截断前的真实行数。
     *
     * @param columns 给用户看的列名，按显示顺序
     * @param rows    单元格文本；嵌套值为紧凑 JSON
     * @param total   截断前的行数
     */
    public record Content(List<String> columns, List<List<String>> rows, int total) {

    }

    /**
     * 禁止实例化。
     */
    private TableMaterial() {

    }

    /**
     * 按路径取节点；路径空白时返回整份报文。
     *
     * @param payload 报文；可空
     * @param path    路径；可空
     * @return 取到的节点；报文缺失时为 {@code null}
     */
    public static @Nullable JsonNode locate(@Nullable JsonNode payload, @Nullable String path) {
        if (Objects.isNull(payload) || payload.isNull() || payload.isMissingNode()) {
            return null;
        }
        if (Strings.isBlank(path)) {
            return payload;
        }
        return JSON.lookupNode(payload, path.trim());
    }

    /**
     * 节点是否不能制成表格：缺失、标量，或既不是数组也不是对象。
     *
     * @param node 节点；可空
     * @return 不能制成表格为 {@code true}
     */
    public static boolean notTabular(@Nullable JsonNode node) {
        return Objects.isNull(node) || node.isNull() || node.isMissingNode() || (!node.isArray() && !node.isObject());
    }

    /**
     * 行数：对象算一行，数组按元素计。
     *
     * @param node 数组或对象
     * @return 行数
     */
    public static int total(JsonNode node) {
        return node.isArray() ? node.size() : 1;
    }

    /**
     * 可显示的字段名：按各行字段首次出现的顺序合并。标量元素单独占一个字段。
     *
     * @param node 数组或对象
     * @return 字段名
     */
    public static List<String> fields(JsonNode node) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (node.isObject()) {
            collect(node, names);
            return List.copyOf(names);
        }
        int size = node.size();
        for (int i = 0; i < size; i++) {
            collect(node.get(i), names);
        }
        return List.copyOf(names);
    }

    /**
     * 给用户看的列名；未填标题的列用字段名。
     *
     * @param columns 要显示的列
     * @return 列名，顺序不变
     */
    public static List<String> titles(List<TableRef.Column> columns) {
        return columns.stream().map(column -> Strings.defaultIfBlank(column.title(), column.field())).toList();
    }

    /**
     * 按指定的列取前 {@code rowMax} 行，单元格为文本；嵌套值写成紧凑 JSON。{@code total} 为截断前行数。
     *
     * @param node    数组或对象
     * @param columns 要显示的列
     * @param rowMax  最多保留的行数
     * @return 表格正文
     */
    public static Content content(JsonNode node, List<TableRef.Column> columns, int rowMax) {
        List<String> names = columns.stream().map(TableRef.Column::field).toList();
        int all = total(node);
        int limit = Math.clamp(rowMax, 0, all);
        List<List<String>> rows = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            rows.add(cells(node.isArray() ? node.get(i) : node, names));
        }
        return new Content(titles(columns), rows, all);
    }

    /**
     * 把一行的字段名并入集合。
     *
     * @param row   一行；对象并入字段，其它非空值并入标量字段
     * @param names 字段名，保持首次出现的顺序
     */
    private static void collect(@Nullable JsonNode row, LinkedHashSet<String> names) {
        if (Objects.isNull(row) || row.isNull() || row.isMissingNode()) {
            return;
        }
        if (!row.isObject()) {
            names.add(SCALAR_FIELD);
            return;
        }
        for (Map.Entry<String, JsonNode> field : row.properties()) {
            names.add(field.getKey());
        }
    }

    /**
     * 按列顺序取出一行的单元格文本。
     *
     * @param row   一行
     * @param names 字段名
     * @return 与列等长的单元格
     */
    private static List<String> cells(@Nullable JsonNode row, List<String> names) {
        List<String> cells = new ArrayList<>(names.size());
        for (String name : names) {
            cells.add(cell(valueOf(row, name)));
        }
        return cells;
    }

    /**
     * 取一行里某字段的值。
     *
     * @param row   一行
     * @param field 字段名
     * @return 值；没有时为 {@code null}
     */
    private static @Nullable JsonNode valueOf(@Nullable JsonNode row, String field) {
        if (Objects.isNull(row) || row.isNull() || row.isMissingNode()) {
            return null;
        }
        if (!row.isObject()) {
            return Objects.equals(field, SCALAR_FIELD) ? row : null;
        }
        return row.get(field);
    }

    /**
     * 单元格文本：嵌套数组或对象写成紧凑 JSON，标量取原文。
     *
     * @param value 值；可空
     * @return 文本；空值为空串
     */
    private static String cell(@Nullable JsonNode value) {
        if (Objects.isNull(value) || value.isNull() || value.isMissingNode()) {
            return "";
        }
        if (value.isObject() || value.isArray()) {
            return JSON.obj2str(value);
        }
        return value.isString() ? value.asString() : JSON.obj2str(value);
    }
}
