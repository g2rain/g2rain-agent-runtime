package com.g2rain.agent.runtime.engine.flow.hydrate;


import com.g2rain.agent.runtime.spec.ArgSpec;
import com.g2rain.agent.runtime.spec.ExtractSpec;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.OutputType;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.spec.SuccessOp;
import com.g2rain.agent.runtime.spec.SuccessSpec;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.spec.ValueRef;
import com.g2rain.agent.runtime.spec.VerifySpec;
import com.g2rain.agent.runtime.spec.SideEffect;
import com.g2rain.agent.runtime.support.PlatformCatalog;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 发布/装载期技能契约校验。任一规则失败则该 Skill 不可用。
 *
 * <p>校验可委派技能不得含 WRITE 工具、写工具须有 success、confirm 仅允许 WRITE、
 * returnDirect 仅允许 NONE、入参 from 与常量互斥、平台引用须在目录内、LIST 产出须有 fields、默认完成目标 target 须是本技能的写工具。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContractValidator {

    /**
     * 平台字段目录，用于校验 {@code platform.*} 引用。
     */
    private final PlatformCatalog platformCatalog;

    /**
     * 收集契约违规项；空列表表示可通过装载。
     *
     * @param contract 技能契约
     * @return 违规清单；无违规时为空列表
     */
    public List<Violation> violations(SkillContract contract) {
        List<Violation> found = new ArrayList<>();
        if (contract.isDelegatable()) {
            for (Map.Entry<String, ToolSpec> entry : contract.getTools().entrySet()) {
                if (entry.getValue().writes()) {
                    // 可委派技能不能带写副作用，避免子图误写
                    found.add(new Violation(Rule.DELEGATABLE_WRITE, "tool:" + entry.getKey()));
                }
            }
        }

        for (Map.Entry<String, ToolSpec> entry : contract.getTools().entrySet()) {
            String toolName = entry.getKey();
            if (Strings.isBlank(toolName)) {
                found.add(new Violation(Rule.TOOL_NAME_BLANK, "tool:"));
                continue;
            }

            ToolSpec tool = entry.getValue();
            if (tool.writes() && Objects.isNull(tool.getSuccess())) {
                found.add(new Violation(Rule.WRITE_WITHOUT_SUCCESS, "tool:" + toolName));
            }

            if (Boolean.TRUE.equals(tool.getConfirm()) && !tool.writes()) {
                found.add(new Violation(Rule.CONFIRM_NON_WRITE, "tool:" + toolName));
            }

            // 直接作答会跳过模型收口，只允许只读工具
            if (Strings.isNotBlank(tool.getReturnDirect()) && tool.sideEffectOrDefault() != SideEffect.NONE) {
                found.add(new Violation(Rule.RETURN_DIRECT_SIDE_EFFECT, "tool:" + toolName));
            }

            if (Objects.nonNull(tool.getVerify()) && !validVerify(contract, tool.getVerify())) {
                found.add(new Violation(Rule.VERIFY_INVALID, "tool:" + toolName + ".verify"));
            }

            warnIfSuccessMisconfigured(toolName, tool);

            for (Map.Entry<String, ArgSpec> argEntry : tool.getArgs().entrySet()) {
                ArgSpec arg = argEntry.getValue();
                String argLoc = "tool:" + toolName + ".arg:" + argEntry.getKey();
                if (Strings.isNotBlank(arg.getFrom()) && Objects.nonNull(arg.getConstant())) {
                    found.add(new Violation(Rule.ARG_FROM_AND_CONSTANT, argLoc));
                }

                if (Strings.isNotBlank(arg.getFrom()) && !ValueRef.isKnown(arg.getFrom())) {
                    found.add(new Violation(Rule.ARG_FROM_UNKNOWN, argLoc));
                }

                // 平台引用只认装载期已解析的 valueRef，不再在校验时重解析 from
                String platformKey = arg.platformKey();
                if (Objects.nonNull(platformKey) && !platformCatalog.supports(platformKey)) {
                    found.add(new Violation(Rule.PLATFORM_UNSUPPORTED, argLoc));
                }

                warnIfPlatformNameWithoutFrom(toolName, argEntry.getKey(), arg);
            }

            for (int i = 0; i < tool.getExtracts().size(); i++) {
                ExtractSpec extract = tool.getExtracts().get(i);
                if (Strings.isBlank(extract.getPath())) {
                    found.add(new Violation(Rule.EXTRACT_PATH_BLANK, "tool:" + toolName + ".extract:" + i));
                }
            }
        }

        for (Map.Entry<String, OutputSpec> entry : contract.getOutputs().entrySet()) {
            OutputSpec output = entry.getValue();
            if (output.typeOrDefault() == OutputType.LIST && Collections.isEmpty(output.getFields())) {
                found.add(new Violation(Rule.LIST_WITHOUT_FIELDS, "output:" + entry.getKey()));
            }
        }

        // 默认完成目标须是本技能声明的写工具
        if (Strings.isNotBlank(contract.getTarget()) && !contract.writes(contract.getTarget())) {
            found.add(new Violation(Rule.TARGET_NOT_WRITE, "target:" + contract.getTarget()));
        }

        return List.copyOf(found);
    }

    /**
     * 参数名像平台键但未声明 {@code from: platform.*} 时打警告，不判失败。
     *
     * @param toolName 工具名
     * @param argPath  参数路径
     * @param arg      参数契约
     */
    private void warnIfPlatformNameWithoutFrom(String toolName, String argPath, ArgSpec arg) {
        if (arg.fromPlatform()) {
            return;
        }

        if (Strings.isNotBlank(arg.getFrom())) {
            return;
        }

        String leaf = JsonCodec.leaf(argPath);
        if (platformCatalog.supports(leaf)) {
            log.warn("[ContractValidator] arg {} on tool {} shares platform key {} but has no from: platform.*",
                argPath, toolName, leaf);
        }
    }

    /**
     * 成功判定配置不完整时打警告，不判失败：没配比较方式运行期按未配置处理；
     * IN、NOT_IN 的期望值不是数组时运行期判定恒不成立。
     *
     * @param toolName 工具名
     * @param tool     工具契约
     */
    private static void warnIfSuccessMisconfigured(String toolName, ToolSpec tool) {
        SuccessSpec success = tool.getSuccess();
        if (Objects.isNull(success) || Strings.isBlank(success.getPath())) {
            return;
        }

        SuccessOp op = success.getOp();
        if (Objects.isNull(op)) {
            log.warn("[ContractValidator] success on tool {} has path {} but no op, treated as unconfigured",
                toolName, success.getPath());
            return;
        }

        JsonNode value = success.getValue();
        boolean listOp = op == SuccessOp.IN || op == SuccessOp.NOT_IN;
        if (listOp && (Objects.isNull(value) || !value.isArray())) {
            log.warn("[ContractValidator] success on tool {} uses {} but value is not an array, never satisfied",
                toolName, op);
        }
    }

    /**
     * 回查工具必须存在且副作用为 NONE。
     *
     * @param contract 技能契约
     * @param verify   回查声明
     * @return 工具存在且为读副作用时为 {@code true}
     */
    private static boolean validVerify(SkillContract contract, VerifySpec verify) {
        if (Strings.isBlank(verify.getTool())) {
            return false;
        }

        ToolSpec target = contract.tool(verify.getTool());
        return Objects.nonNull(target) && target.sideEffectOrDefault() == SideEffect.NONE;
    }

    /**
     * 契约违规项：规则编码与位置。
     *
     * @param rule     规则编码
     * @param location 违规位置（如 {@code tool:x.arg:y}）
     */
    public record Violation(Rule rule, String location) {

    }

    /**
     * 契约校验规则编码。
     */
    public enum Rule {

        /**
         * 可委派技能含写工具。
         */
        DELEGATABLE_WRITE,

        /**
         * 工具名为空。
         */
        TOOL_NAME_BLANK,

        /**
         * 写工具缺少 success。
         */
        WRITE_WITHOUT_SUCCESS,

        /**
         * 非写工具声明 confirm。
         */
        CONFIRM_NON_WRITE,

        /**
         * returnDirect 配了非 NONE 副作用。
         */
        RETURN_DIRECT_SIDE_EFFECT,

        /**
         * 回查声明无效。
         */
        VERIFY_INVALID,

        /**
         * 入参同时声明 from 与常量。
         */
        ARG_FROM_AND_CONSTANT,

        /**
         * 入参 from 前缀未知。
         */
        ARG_FROM_UNKNOWN,

        /**
         * 平台引用不在目录内。
         */
        PLATFORM_UNSUPPORTED,

        /**
         * 抽取 path 为空。
         */
        EXTRACT_PATH_BLANK,

        /**
         * LIST 产出未声明 fields。
         */
        LIST_WITHOUT_FIELDS,

        /**
         * 默认完成目标不是本技能写工具。
         */
        TARGET_NOT_WRITE
    }
}
