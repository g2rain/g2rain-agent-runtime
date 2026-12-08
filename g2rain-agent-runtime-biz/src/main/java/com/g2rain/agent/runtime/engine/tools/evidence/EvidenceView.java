package com.g2rain.agent.runtime.engine.tools.evidence;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.support.JsonClip;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 超限成功报文给模型的证据视图：证据 id、结构摘要、预览和回读提示。
 *
 * <p>预览沿用保结构裁剪。完整报文不在这里，模型按提示用回读工具再取。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
public final class EvidenceView {

    /**
     * 证据 id。
     */
    public static final String EVIDENCE_ID = "evidenceId";

    /**
     * 是否只给出部分内容。
     */
    public static final String PARTIAL = "partial";

    /**
     * 结构摘要。
     */
    public static final String SHAPE = "shape";

    /**
     * 保结构预览。
     */
    public static final String PREVIEW = "preview";

    /**
     * 如何读完整内容。
     */
    public static final String READ = "read";

    /**
     * 把预览文本解析回节点。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 静态构建工具，禁止实例化。
     */
    private EvidenceView() {

    }

    /**
     * 组装证据视图。
     *
     * <pre>{@code
     * ObjectNode view = EvidenceView.of(evidenceId, payload, react);
     * }</pre>
     *
     * @param evidenceId 证据 id
     * @param payload    完整报文
     * @param cfg        结构深度、字段上限和预览字符预算
     * @return 证据视图
     */
    public static ObjectNode of(String evidenceId, JsonNode payload, RuntimeProperties.React cfg) {
        ObjectNode view = JsonNodeFactory.instance.objectNode();
        view.put(EVIDENCE_ID, evidenceId);
        view.put(PARTIAL, true);
        view.set(SHAPE, EvidenceShape.of(payload, cfg.getShapeMaxDepth(), cfg.getShapeMaxFields()));
        // 预览是合法 JSON，嵌回视图而不是再包一层字符串
        view.set(PREVIEW, JSON.str2node(JsonClip.of(payload, cfg.getPreviewMaxChars())));
        view.put(READ, ModelHint.EVIDENCE_READ.text());
        return view;
    }
}
