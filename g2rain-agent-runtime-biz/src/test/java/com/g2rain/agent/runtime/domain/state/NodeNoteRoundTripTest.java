package com.g2rain.agent.runtime.domain.state;

import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.task.DelegateResult;
import com.g2rain.agent.runtime.domain.state.task.EntitySeed;
import com.g2rain.agent.runtime.domain.state.task.NodeSpace;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.engine.state.DefaultNodeScope;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.HashCodec;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 平台便签：写入 → NodeSpace 经 HashCodec 往返 → {@link DefaultNodeScope} 构造还原 → 读回等价。
 *
 * @author alpha
 * @since 2026/12/10
 */
class NodeNoteRoundTripTest {

    /**
     * awaiting 便签往返后仍为等待的子节点 id。
     */
    @Test
    void awaiting_roundTrip_readsSame() {
        DefaultNodeScope scope = scope();
        scope.note(NodeNote.AWAITING, "child-9");

        DefaultNodeScope loaded = reload(scope);

        assertThat(loaded.note(NodeNote.AWAITING)).isEqualTo("child-9");
    }

    /**
     * delegateResult 便签往返后与写入等价。
     */
    @Test
    void delegateResult_roundTrip_readsSame() {
        DefaultNodeScope scope = scope();
        DelegateResult written = new DelegateResult("cms.write", NodeStatus.FAILED, "E1", "子节点失败");
        scope.note(NodeNote.DELEGATE_RESULT, written);

        DefaultNodeScope loaded = reload(scope);

        assertThat(loaded.note(NodeNote.DELEGATE_RESULT)).isEqualTo(written);
    }

    /**
     * gatedWrite 便签往返后与写入等价。
     */
    @Test
    void gatedWrite_roundTrip_readsSame() {
        DefaultNodeScope scope = scope();
        ObjectNode args = JsonNodeFactory.instance.objectNode().put("id", "1");
        PendingAction written = new PendingAction("call-1", "save", args, List.of("注意去重"));
        scope.note(NodeNote.GATED_WRITE, written);

        DefaultNodeScope loaded = reload(scope);

        assertThat(loaded.note(NodeNote.GATED_WRITE)).isEqualTo(written);
    }

    /**
     * entityOutputs 便签往返后与写入等价。
     */
    @Test
    void entityOutputs_roundTrip_readsSame() {
        DefaultNodeScope scope = scope();
        ObjectNode attrs = JsonNodeFactory.instance.objectNode().put("title", "文章");
        List<EntitySeed> written = List.of(new EntitySeed("article", "a1", "文章A", attrs));
        scope.note(NodeNote.ENTITY_OUTPUTS, written);

        DefaultNodeScope loaded = reload(scope);

        assertThat(loaded.note(NodeNote.ENTITY_OUTPUTS)).isEqualTo(written);
    }

    /**
     * guardDenial 便签往返后仍为被拒工具名。
     */
    @Test
    void guardDenial_roundTrip_readsSame() {
        DefaultNodeScope scope = scope();
        scope.note(NodeNote.GUARD_DENIAL, "save");

        DefaultNodeScope loaded = reload(scope);

        assertThat(loaded.note(NodeNote.GUARD_DENIAL)).isEqualTo("save");
    }

    /**
     * guardLookup 便签往返后仍为待补查工具名。
     */
    @Test
    void guardLookup_roundTrip_readsSame() {
        DefaultNodeScope scope = scope();
        scope.note(NodeNote.GUARD_LOOKUP, "lookup");

        DefaultNodeScope loaded = reload(scope);

        assertThat(loaded.note(NodeNote.GUARD_LOOKUP)).isEqualTo("lookup");
    }

    /**
     * 写入 → NodeSpace Hash 编解码 → 经 {@link DefaultNodeScope} 构造做类型还原。
     *
     * @param scope 已写便签的节点
     * @return 往返后的节点视图
     */
    private static DefaultNodeScope reload(DefaultNodeScope scope) {
        NodeSpace space = new NodeSpace(scope.inputs(), scope.outputs(), scope.state(),
            scope.rounds(), scope.tokens(), scope.actions());
        NodeSpace decoded = Objects.requireNonNull(HashCodec.toObject(HashCodec.toHash(space), NodeSpace.class));
        // 构造期按 NodeNote 类型还原便签，读路径不再转换
        return new DefaultNodeScope(scope.turn(), scope.nodeId(), decoded.inputs(), decoded.outputs(),
            decoded.state(), new ArrayList<>(), new ArrayList<>(decoded.actions()), decoded.rounds(),
            decoded.tokens());
    }

    /**
     * 空节点视图，供写入便签。
     *
     * @return 可写便签的节点作用域
     */
    private static DefaultNodeScope scope() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 0L, "trace", System.currentTimeMillis());
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
        return new DefaultNodeScope(turn, "n1", Map.of(), Map.of(), Map.of(), new ArrayList<>(), new ArrayList<>(),
            0, 0L);
    }
}
