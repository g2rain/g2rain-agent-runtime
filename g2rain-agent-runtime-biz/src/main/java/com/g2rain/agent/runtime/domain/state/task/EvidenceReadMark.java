package com.g2rain.agent.runtime.domain.state.task;

import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * 一次证据回读的位置：只记读了哪、从哪一页读了几条，不记结果正文。
 *
 * <p>节点重入时据此还原成读取存根，模型需要原文时再读。</p>
 *
 * @param evidenceId 证据 id
 * @param path       路径；整份为空
 * @param offset     数组起始下标；非数组为 0
 * @param count      实际返回的条数；非数组为 0
 * @author alpha
 * @since 2026/12/8
 */
public record EvidenceReadMark(String evidenceId, @Nullable String path, int offset, int count) {

    /**
     * 回读工具名。
     */
    public static final String TOOL = "builtin_evidence_read";

    /**
     * 序列化与解析。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 序列化为记账文本。
     *
     * @return JSON 文本
     */
    public String json() {
        return JSON.obj2str(this);
    }

    /**
     * 从记账文本还原；不是回读标记时为空。
     *
     * @param text 节点动作上的说明
     * @return 标记；解析不到证据 id 时为空
     */
    public static @Nullable EvidenceReadMark parse(@Nullable String text) {
        if (Strings.isBlank(text)) {
            return null;
        }

        try {
            EvidenceReadMark mark = JSON.str2obj(text, EvidenceReadMark.class);
            if (Objects.isNull(mark) || Strings.isBlank(mark.evidenceId())) {
                return null;
            }
            return mark;
        } catch (RuntimeException _) {
            return null;
        }
    }

    /**
     * 本段读取的结束下标（不含）。
     *
     * @return {@code offset + count}
     */
    public int end() {
        return offset + count;
    }
}
