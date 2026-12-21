package com.g2rain.agent.runtime.engine.state;

import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TaskRecords} 任务记录构造。
 *
 * @author alpha
 * @since 2026/12/10
 */
class TaskRecordsTest {

    @Test
    void of_clipsRequestAndKeepsOnlyThisTaskEntities() {
        TaskMetadata task = new TaskMetadata();
        task.setTaskId("t1");
        task.setAgentId(9L);
        task.setGoalSummary("目标");
        task.setStatus(TaskStatus.SUCCEEDED);
        task.setFinalMessage("完成");
        task.setRequest("x".repeat(320));
        task.setGoalMet(true);

        Map<String, EntityEntry> entities = new HashMap<>();
        entities.put("article:b",
            new EntityEntry("article", "b", "B", JsonNodeFactory.instance.objectNode(), "t1", null, 2L, 1));
        entities.put("article:a",
            new EntityEntry("article", "a", "A", JsonNodeFactory.instance.objectNode(), "t1", null, 1L, 1));
        entities.put("article:other",
            new EntityEntry("article", "other", "O", JsonNodeFactory.instance.objectNode(), "t2", null, 3L, 1));
        ConversationFence fence = new ConversationFence("c1", "u1", "t1", 1L, "trace", System.currentTimeMillis());
        DefaultTurnScope scope = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), entities,
            task, new TaskGraph(), null, new HashMap<>(), null, new HashMap<>(), 60);

        TaskRecord record = TaskRecords.of(task, scope);

        assertThat(record.taskId()).isEqualTo("t1");
        assertThat(record.agentId()).isEqualTo(9L);
        assertThat(record.goal()).isEqualTo("目标");
        assertThat(record.status()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(record.summary()).isEqualTo("完成");
        assertThat(record.request()).hasSize(300);
        assertThat(record.goalMet()).isTrue();
        assertThat(record.entityKeys()).containsExactly("article:a", "article:b");
        assertThat(record.attachments()).isEmpty();
        assertThat(record.closedAt()).isPositive();
    }
}
