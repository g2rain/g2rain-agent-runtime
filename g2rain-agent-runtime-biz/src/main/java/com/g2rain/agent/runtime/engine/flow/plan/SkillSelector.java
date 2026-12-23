package com.g2rain.agent.runtime.engine.flow.plan;


import com.fasterxml.jackson.annotation.JsonInclude;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.model.ModelUse;
import com.g2rain.agent.runtime.support.FailureCategory;
import com.g2rain.agent.runtime.support.prompt.SkillCandidatePrompt;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.support.ChatCompletionRequests;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 技能候选筛选：从白名单中让模型挑出本轮所需技能（含前置技能）。
 *
 * @author alpha
 * @since 2026/10/12
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SkillSelector {

    /**
     * JSON 编解码器：拼 prompt、解析模型应答。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();


    /**
     * 模型网关。
     */
    private final ModelGateway modelGateway;


    /**
     * 运行时配置：候选技能数量上限。
     */
    private final RuntimeProperties runtimeProperties;


    /**
     * 能力说明目录：向筛选介绍任何步骤都能使用的通用能力。
     */
    private final CapabilityCatalog capabilityCatalog;


    /**
     * 从白名单筛本轮候选技能。
     *
     * <p>返回空列表表示不需要业务技能，由规划直接用通用能力执行；调用或解析失败退回全量。
     * 输入数据字段用途见 {@link SkillCandidateView}；提示词见 {@link SkillCandidatePrompt}。
     *
     * @param ctx       本轮上下文
     * @param whitelist 技能白名单
     * @param goal      规划目标
     * @return 筛选结论；不需要业务技能时候选为空；解析失败、缺字段或调用异常时候选为全量白名单
     */
    Selection select(TurnContext ctx, List<SkillItem> whitelist, String goal) {
        try {
            RuntimeProperties.Plan cfg = runtimeProperties.getPlan();
            String rawInput = ctx.getRequest().getUserInput();
            String combined = ctx.getTurn().userInputWithAttachments(rawInput);
            String userPrompt = JSON.obj2str(new SkillCandidateView(
                combined, goal, whitelist, capabilityCatalog.summaries()
            ));

            CandidateSkillsAnswer answer = modelGateway.chatObject(
                ModelUse.SKILL_CANDIDATE,
                ctx.getRequest().getModel(),
                ChatCompletionRequests.of()
                    .system(SkillCandidatePrompt.SYSTEM)
                    .user(SkillCandidatePrompt.USER.formatted(userPrompt))
                    .build(),
                CandidateSkillsAnswer.class
            );
            if (Objects.isNull(answer) || Objects.isNull(answer.candidateSkillKeys())) {
                // 解析失败或缺字段：退回全量，由后续规划再筛
                log.debug("skill candidates unparsed or incomplete");
                return Selection.of(whitelist);
            }
            if (answer.candidateSkillKeys().isEmpty()) {
                // 模型明确给出空数组：不需要业务技能
                return Selection.of(List.of());
            }

            List<String> keys = answer.candidateSkillKeys().stream()
                .filter(Strings::isNotBlank)
                .map(String::trim)
                .toList();

            Set<String> white = whitelist.stream().map(SkillItem::skillKey).collect(Collectors.toSet());
            Map<String, SkillItem> byKey = whitelist.stream().collect(Collectors.toMap(
                SkillItem::skillKey, s -> s, (a, _) -> a
            ));

            int max = Math.max(1, cfg.getMaxCandidates());
            List<SkillItem> ordered = keys.stream()
                .filter(white::contains)
                .distinct()
                .map(byKey::get)
                .filter(Objects::nonNull)
                .limit(max)
                .toList();

            // 选出的技能都不在目录中：退回全量
            return ordered.isEmpty()
                ? Selection.of(whitelist)
                : new Selection(ordered, Boolean.TRUE.equals(answer.useCapabilities()));
        } catch (RuntimeException ex) {
            // 模型额度、密钥等致命失败不降级，交给收口按分类回复
            FailureCategory.throwIfFatal(ex);
            log.error("failed to select", ex);
            // 调用异常：不阻断规划，退回全量候选
            Trace.at(TraceStage.PLAN, "candidates_failed")
                .kv("error", ex.getClass().getSimpleName() + ": " + ex.getMessage())
                .warn();
            return Selection.of(whitelist);
        }
    }

    /**
     * 筛选结论。
     *
     * @param skills          本轮候选技能；不需要业务技能时为空列表
     * @param useCapabilities 目标中是否还有候选技能完成不了、要用通用能力完成的部分
     */
    record Selection(List<SkillItem> skills, boolean useCapabilities) {

        /**
         * 只有候选技能的结论。
         *
         * @param skills 候选技能
         * @return 筛选结论
         */
        static Selection of(List<SkillItem> skills) {
            return new Selection(skills, false);
        }
    }

    /**
     * 技能候选模型的 JSON 形状。
     *
     * @param candidateSkillKeys 模型挑出的 skillKey；可空
     * @param useCapabilities    是否还需要通用能力；可空，按不需要处理
     */
    record CandidateSkillsAnswer(@Nullable List<String> candidateSkillKeys, @Nullable Boolean useCapabilities) {

    }

    /**
     * 技能候选筛选的 user JSON。
     *
     * <pre>
     * input  — 用户原话，用来匹配相关技能
     * goal   — 目标摘要，与 input 互补（要对准办成什么）
     * skills — skillKey + semanticDesc：只能从这里挑候选；短描述做相关判断
     * capabilities — 任何步骤都能用的通用能力；不是技能，为空不输出
     * </pre>
     *
     * @param input  用户原话；可空时按空串入模型
     * @param goal   目标摘要；可空时按空串入模型
     * @param skills 候选短目录
     * @param capabilities 通用能力说明；没有时为空列表，不出现
     */
    private record SkillCandidateView(@Nullable String input, @Nullable String goal, List<SkillItem> skills,
                                      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> capabilities) {
        SkillCandidateView {
            input = Objects.toString(input, "");
            goal = Objects.toString(goal, "");
            skills = List.copyOf(skills);
            capabilities = List.copyOf(capabilities);
        }
    }
}
