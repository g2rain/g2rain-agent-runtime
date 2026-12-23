package com.g2rain.agent.runtime.domain.state.task;

/**
 * 节点冷存储报文类型，对应 {@code task_node_payload.payload_type}。
 *
 * <p>热状态放不下的大 JSON 落到冷表后，用本枚举区分报文类型，回源时按类型读行。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
public enum PayloadType {

    /**
     * 证据报文。
     * <p>超过内联上限的工具原始返回，由 {@link EvidenceHead#payloadId()} 回源。</p>
     */
    ARTIFACT
}
