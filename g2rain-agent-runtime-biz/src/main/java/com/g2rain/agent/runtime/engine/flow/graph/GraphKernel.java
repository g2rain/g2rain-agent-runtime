package com.g2rain.agent.runtime.engine.flow.graph;


import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.GraphStep;

import java.util.List;

/**
 * GraphKernel（图内核）：根据当前执行帧，决定本拍图上要做的下一步。
 * <p>
 * 只产出 {@link Decision}（步骤 + 待应用效果），不直接改写任务记忆或会话记忆。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
public interface GraphKernel {

    /**
     * 本拍决定：要走的步骤，以及本拍先落地的图效果。
     *
     * <p>效果由 {@link EffectHandler} 应用；内核不算完就改节点或任务。</p>
     *
     * @param step    本拍步骤（唤醒、关挂起、跑波、空闲收口）
     * @param effects 随步骤交出的效果；没有时为空列表
     * @author alpha
     * @since 2026/12/10
     */
    record Decision(GraphStep step, List<GraphEffect> effects) {

        /**
         * 没有伴随效果的决定。
         *
         * @param step 本拍步骤
         */
        public Decision(GraphStep step) {
            this(step, List.of());
        }
    }

    /**
     * 计算本拍决定。
     *
     * @param frame 当前图执行帧
     * @return 步骤与待应用效果
     */
    Decision next(GraphFrame frame);
}
