package com.g2rain.agent.runtime.domain.state;


import com.g2rain.agent.runtime.domain.state.task.DelegateResult;
import com.g2rain.agent.runtime.domain.state.task.EntitySeed;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import tools.jackson.core.type.TypeReference;

import java.util.List;

/**
 * 节点私有平台便签：线上名 {@link #wire()} 绑定值类型 {@link #type()}；平台读写只走本类型常量。
 *
 * @param <T> 便签值类型
 * @author alpha
 * @since 2026/12/10
 */
public final class NodeNote<T> {

    /**
     * 等待前置。
     * <p>正在等待的前置任务图节点 id；委派未完成时写入。</p>
     */
    public static final NodeNote<String> AWAITING = new NodeNote<>("awaiting", new TypeReference<>() {
    });

    /**
     * 委派收口观察。
     * <p>值为 {@link DelegateResult}；投影消费后清除。</p>
     */
    public static final NodeNote<DelegateResult> DELEGATE_RESULT = new NodeNote<>("delegateResult",
        new TypeReference<>() {
        });

    /**
     * 产出实体候选。
     * <p>finish 时放下的 output 实体，persist 时并入会话记忆。</p>
     */
    public static final NodeNote<List<EntitySeed>> ENTITY_OUTPUTS = new NodeNote<>("entityOutputs",
        new TypeReference<>() {
        });

    /**
     * 待批写调用。
     * <p>值为 {@link PendingAction}：写闸以 APPROVAL_REQUIRED
     * 拦下的那次调用（工具名 + 绑定后参数 + 摘要）；审批消费后清除。</p>
     */
    public static final NodeNote<PendingAction> GATED_WRITE = new NodeNote<>("gatedWrite", new TypeReference<>() {
    });

    /**
     * 前置条件拒绝。
     * <p>值为工具名：业务调用被前置条件以 {@code GUARD_DENIED} 拦下时写入；该工具之后放行或节点追问挂起时清除。
     * 存在期间由用户决定如何处理：不能失败，也不能执行其他写操作。</p>
     */
    public static final NodeNote<String> GUARD_DENIAL = new NodeNote<>("guardDenial", new TypeReference<>() {
    });

    /**
     * 前置条件补查。
     * <p>值为工具名：业务调用被前置条件以 {@code GUARD_LOOKUP} 拦下时写入；该工具之后放行或被拒绝时清除。
     * 存在期间须先补查并重新调用，不能追问、失败或完成。</p>
     */
    public static final NodeNote<String> GUARD_LOOKUP = new NodeNote<>("guardLookup", new TypeReference<>() {
    });

    /**
     * 全部平台保留键常量列表。
     */
    private static final List<NodeNote<?>> ALL = List.of(
        AWAITING, DELEGATE_RESULT, ENTITY_OUTPUTS, GATED_WRITE, GUARD_DENIAL, GUARD_LOOKUP);

    /**
     * Redis / Hash 字段名。
     */
    private final String wire;

    /**
     * 便签值的反序列化类型。
     */
    private final TypeReference<T> type;

    /**
     * @param wire 线上名
     * @param type 值类型
     */
    private NodeNote(String wire, TypeReference<T> type) {
        this.wire = wire;
        this.type = type;
    }

    /**
     * 全部平台保留键，供 {@code builtin_state_set} 拒写检查与构造期类型还原。
     *
     * @return 不可变常量列表
     */
    public static List<NodeNote<?>> all() {
        return ALL;
    }

    /**
     * @return 便签键线上名
     */
    public String wire() {
        return wire;
    }

    /**
     * @return 便签值类型
     */
    public TypeReference<T> type() {
        return type;
    }
}
