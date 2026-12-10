package com.g2rain.agent.runtime.domain.state.progress;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TurnProgress}：开始、结束与 {@code finishAll} 的步骤状态与父子关系。
 *
 * @author alpha
 * @since 2026/12/10
 */
class TurnProgressTest {

    /**
     * 开始：顶层无父；嵌套步骤的上级是当前最内层进行中步骤。
     */
    @Test
    void start_setsStatusAndParent() {
        TurnProgress progress = new TurnProgress();

        ProgressStep route = only(progress.start(StepStage.ROUTE, null, "路由", null, null, null));
        ProgressStep node = only(progress.start(StepStage.NODE, null, "节点", "t1", "n1", null));

        assertThat(route.getStatus()).isEqualTo(StepStatus.RUNNING);
        assertThat(route.getParentStepId()).isNull();
        assertThat(node.getStatus()).isEqualTo(StepStatus.RUNNING);
        assertThat(node.getParentStepId()).isEqualTo(route.getStepId());
        assertThat(node.getTaskId()).isEqualTo("t1");
        assertThat(node.getNodeId()).isEqualTo("n1");
    }

    /**
     * 同环节再开一步：仍在进行的同环节步骤（含子步骤）自动完成。
     */
    @Test
    void start_sameStage_finishesPreviousWithChildren() {
        TurnProgress progress = new TurnProgress();
        ProgressStep round1 = only(progress.start(StepStage.ROUND, null, "第1轮", "t1", "n1", 1));
        ProgressStep model = only(progress.start(StepStage.MODEL, null, "模型", "t1", "n1", null));

        List<ProgressStep> changed = progress.start(StepStage.ROUND, null, "第2轮", "t1", "n1", 2);

        assertThat(changed).hasSize(3);
        assertThat(changed.get(0).getStepId()).isEqualTo(model.getStepId());
        assertThat(changed.get(0).getStatus()).isEqualTo(StepStatus.DONE);
        assertThat(changed.get(1).getStepId()).isEqualTo(round1.getStepId());
        assertThat(changed.get(1).getStatus()).isEqualTo(StepStatus.DONE);
        assertThat(changed.get(2).getTitle()).isEqualTo("第2轮");
        assertThat(changed.get(2).getStatus()).isEqualTo(StepStatus.RUNNING);
        assertThat(changed.get(2).getParentStepId()).isNull();
    }

    /**
     * 结束目标步骤时，其下仍在进行的子步骤按同一状态一并结束（先子后父）。
     */
    @Test
    void finish_closesChildrenThenSelf() {
        TurnProgress progress = new TurnProgress();
        ProgressStep node = only(progress.start(StepStage.NODE, null, "节点", "t1", "n1", null));
        ProgressStep round = only(progress.start(StepStage.ROUND, null, "轮次", "t1", "n1", 1));
        ProgressStep tool = only(progress.start(StepStage.TOOL, null, "工具", "t1", "n1", null));

        List<ProgressStep> changed = progress.finish(node.getStepId(), StepStatus.FAILED, "失败说明", "E1", null);

        assertThat(changed).extracting(ProgressStep::getStepId)
            .containsExactly(tool.getStepId(), round.getStepId(), node.getStepId());
        assertThat(changed).allMatch(step -> step.getStatus() == StepStatus.FAILED);
        assertThat(changed).allMatch(step -> "E1".equals(step.getErrorCode()));
        assertThat(node.getDetail()).isEqualTo("失败说明");
        assertThat(tool.getDetail()).isNull();
        assertThat(progress.find(node.getStepId()).getElapsedMs()).isNotNull();
    }

    /**
     * 已结束或不存在的步骤再 finish：返回空，不改状态。
     */
    @Test
    void finish_alreadyDoneOrMissing_returnsEmpty() {
        TurnProgress progress = new TurnProgress();
        ProgressStep route = only(progress.start(StepStage.ROUTE, null, "路由", null, null, null));
        progress.finish(route.getStepId(), StepStatus.DONE, null, null, null);

        assertThat(progress.finish(route.getStepId(), StepStatus.FAILED, "再失败", null, null)).isEmpty();
        assertThat(route.getStatus()).isEqualTo(StepStatus.DONE);
        assertThat(progress.finish("missing", StepStatus.DONE, null, null, null)).isEmpty();
    }

    /**
     * finishAll：从最外层起结束全部进行中步骤（先内后外）。
     */
    @Test
    void finishAll_closesOpenInnermostFirst() {
        TurnProgress progress = new TurnProgress();
        ProgressStep route = only(progress.start(StepStage.ROUTE, null, "路由", null, null, null));
        ProgressStep node = only(progress.start(StepStage.NODE, null, "节点", "t1", "n1", null));

        List<ProgressStep> changed = progress.finishAll(StepStatus.DONE, null);

        assertThat(changed).extracting(ProgressStep::getStepId)
            .containsExactly(node.getStepId(), route.getStepId());
        assertThat(changed).allMatch(step -> step.getStatus() == StepStatus.DONE);
        assertThat(progress.finishAll(StepStatus.FAILED, "E2")).isEmpty();
    }

    private static ProgressStep only(List<ProgressStep> changed) {
        assertThat(changed).hasSize(1);
        return changed.getFirst();
    }
}
