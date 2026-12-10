package com.g2rain.agent.runtime.engine.flow.graph;


import com.g2rain.agent.runtime.domain.execute.ExecutorResult;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.state.task.HaltReason;
import com.g2rain.agent.runtime.domain.state.task.PendingAction;
import com.g2rain.agent.runtime.domain.state.task.RejectedAction;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.common.utils.Collections;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * GraphEffect（图副作用）：本拍归约后、待应用到帧/图上的动作。
 * <p>
 * 含：标记节点、记下拒绝、保存挂起、清除挂起、停图挂回执。执行步骤由各环节经 {@code StepEvents} 直接推送，不走副作用。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
public sealed interface GraphEffect {

    /**
     * 保存任务级挂起检查点（追问/审批等）。
     *
     * @param nodeId         焦点节点 ID
     * @param haltReason     停下等用户的原因；决定检查点类型
     * @param question       面向用户的追问/说明；可空
     * @param allowedActions 允许的恢复动作
     * @param pendingAction  待批动作；可空
     * @param expectedFields 仍缺的参数路径；可空
     * @param suggestions    ASK 快捷气泡；可空
     */
    record SaveSuspend(String nodeId, HaltReason haltReason, @Nullable String question,
                       List<ResumeAction> allowedActions, @Nullable PendingAction pendingAction,
                       @Nullable List<String> expectedFields,
                       @Nullable List<String> suggestions) implements GraphEffect {

        /**
         * 便捷构造：allowedActions 由检查点类型默认动作填充。
         *
         * @param nodeId         焦点节点 ID
         * @param haltReason     停下等用户的原因
         * @param question       面向用户的说明；可空
         * @param pendingAction  待批动作；可空
         * @param expectedFields 仍缺的参数路径；可空
         * @param suggestions    ASK 快捷气泡；可空
         */
        public SaveSuspend(String nodeId, HaltReason haltReason, @Nullable String question,
                           @Nullable PendingAction pendingAction,
                           @Nullable List<String> expectedFields,
                           @Nullable List<String> suggestions) {
            this(nodeId, haltReason, question, haltReason.checkpointType().defaultActions(), pendingAction,
                expectedFields, suggestions);
        }

        /**
         * 转成任务级 {@link TaskCheckpoint}（协议壳，不含 ReAct ChatMessage）。
         *
         * @return 检查点
         */
        public TaskCheckpoint toCheckpoint() {
            TaskCheckpoint checkpoint = new TaskCheckpoint();
            checkpoint.setCheckpointId(RuntimeUtils.uuid());
            checkpoint.setNodeId(nodeId);
            checkpoint.setType(haltReason.checkpointType());
            checkpoint.setHaltReason(haltReason);
            checkpoint.setQuestion(question);
            checkpoint.setAllowedActions(new ArrayList<>(allowedActions));
            checkpoint.setPendingAction(pendingAction);

            if (Collections.isNotEmpty(suggestions)) {
                checkpoint.setSuggestions(new ArrayList<>(suggestions));
            }

            if (Collections.isNotEmpty(expectedFields)) {
                checkpoint.setExpectedFields(new ArrayList<>(expectedFields));
            }

            return checkpoint;
        }
    }

    /**
     * 消费任务级挂起检查点：节点被唤醒，或用户拒绝、取消而关闭挂起时产生。
     *
     * @param nodeId 被唤醒或关闭的节点 ID（消费检查点按 task）
     */
    record ClearSuspend(String nodeId) implements GraphEffect {

    }

    /**
     * 停图：把任务级执行回执挂到帧上，结束主循环。
     *
     * @param result 执行回执
     */
    record Halt(ExecutorResult result) implements GraphEffect {

    }

    /**
     * 把图上某个节点标成目标状态，并带上失败码与说明。
     *
     * <p>只描述要写成什么样，真正改节点的是 {@link EffectHandler}。成功、跳过、回醒时错误信息为空。</p>
     *
     * @param nodeId       节点 id
     * @param status       要写成的状态
     * @param errorCode    失败码；没有为空
     * @param errorMessage 失败说明；没有为空
     * @author alpha
     * @since 2026/12/10
     */
    record MarkNode(String nodeId, NodeStatus status, @Nullable String errorCode,
                    @Nullable String errorMessage) implements GraphEffect {

        /**
         * 不带错误码与说明的节点标记。
         *
         * @param nodeId 节点 id
         * @param status 要写成的状态
         * @return 错误信息均为 {@code null} 的标记
         */
        public static MarkNode of(String nodeId, NodeStatus status) {
            return new MarkNode(nodeId, status, null, null);
        }
    }

    /**
     * 记下用户拒绝的待批动作，供后续任务还原已经给出的参数。
     *
     * @param rejection 被拒绝的动作（工具名与脱敏后的参数）
     * @author alpha
     * @since 2026/12/10
     */
    record RecordRejection(RejectedAction rejection) implements GraphEffect {

    }
}
