package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("会话内模型容量查找")
class ModelCapacityLookupTest {

    @Test
    @DisplayName("指定模型按该模型名查；未指定查缺省选中")
    void lookupByRequestedOrDefault() {
        DefaultTurnScope turn = turn();
        turn.putModelCapacity("a", new ModelCapacity(111, 11, true, false));
        turn.putModelCapacity("b", new ModelCapacity(222, 22, false, true));
        turn.recordDefaultSelectedModel("b");

        assertThat(turn.capacityFor("a").contextWindow()).isEqualTo(111);
        assertThat(turn.capacityFor(null).contextWindow()).isEqualTo(222);
        assertThat(turn.capacityFor("missing")).isNull();
    }

    @Test
    @DisplayName("跨轮沿用：写后读仍在")
    void persistsInTurnScope() {
        DefaultTurnScope turn = turn();
        turn.putModelCapacity("a", new ModelCapacity(64000, 4000, null, null));
        turn.recordDefaultSelectedModel("a");

        TurnScope view = turn;
        assertThat(view.modelCapacity("a").contextWindow()).isEqualTo(64000);
        assertThat(view.defaultSelectedModel()).isEqualTo("a");
        assertThat(view.modelCapacities()).containsOnlyKeys("a");
    }

    private static DefaultTurnScope turn() {
        ConversationFence fence = new ConversationFence("c1", "u1", null, 1L, "trace", 1L);
        return TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            null, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);
    }
}
