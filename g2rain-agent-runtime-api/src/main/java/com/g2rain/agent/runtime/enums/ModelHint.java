package com.g2rain.agent.runtime.enums;


import com.g2rain.common.utils.Strings;

import java.util.Objects;

/**
 * 给模型的纠偏/观察文案：码 + zh-CN 默认句。
 *
 * <p>工具观测的非成功文案分两类：原因（说明发生了什么）与下一步（{@code NEXT_*}，说明模型该做什么），
 * 由观测统一拼成"原因。下一步：…"。例：{@code ARG_MISSING_REQUIRED} + {@code NEXT_FILL_ARGS}。</p>
 *
 * @author alpha
 * @since 2026/10/4
 */
public enum ModelHint {

    ARG_JSON_INVALID("model.arg.json_invalid", "入参 JSON 非法：{detail}"),
    ARG_NOT_OBJECT("model.arg.not_object", "入参须为 JSON 对象"),
    ARG_MISSING_REQUIRED("model.arg.missing_required", "缺少必填参数 [{fields}]"),

    PARAM_CALL_TOOL("model.param.call_tool", "参数 [{path}] 须来自工具 [{tool}] 的查询结果"),
    PARAM_ASK_USER("model.param.ask_user", "参数 [{fields}] 需要用户提供或确认"),
    PARAM_ARRAY_LEN_MISMATCH("model.param.array_len_mismatch", "参数数组有 {target} 条，与查询结果的 {working} 条不一致"),
    PARAM_MISSING_TRUSTED("model.param.missing_trusted", "缺少可信来源参数 [{key}]"),
    PARAM_COLLECTION_CALL_TOOL("model.param.collection_call_tool", "集合字段 [{path}] 须来自工具 [{tool}] 的查询结果"),
    PARAM_NEED_EVIDENCE("model.param.need_evidence", "参数 [{path}] 须来自工具 [{tool}] 的查询结果，不能由模型填写"),
    PARAM_NEED_EVIDENCE_NO_TOOL("model.param.need_evidence_no_tool", "参数 [{path}] 须来自工具查询结果，不能由模型填写"),
    PARAM_NO_SYNTHETIC("model.param.no_synthetic", "参数 [{path}] 不能由模型填写"),

    USER_CONFIRMED("model.user.confirmed", "用户已确认执行 [{tool}]"),
    USER_VERIFIED("model.user.verified", "用户确认写操作 [{tool}] 已生效"),
    USER_UNVERIFIED("model.user.unverified", "用户确认写操作 [{tool}] 未生效"),
    USER_ANSWERED("model.user.answered", "用户回答了追问「{question}」（对应参数 {fields}）：{answer}"),
    USER_ANSWERED_PLAIN("model.user.answered_plain", "用户回答了追问「{question}」：{answer}"),

    WRITE_NEED_APPROVAL("model.write.need_approval", "该写操作须经用户确认"),
    WRITE_GATED_PENDING("model.write.gated_pending", "已有待确认的写操作 [{tool}]，一次只能申请确认一个写操作"),
    WRITE_REUSED("model.write.reused", "已复用历史写证据"),
    WRITE_DECISION_PENDING("model.write.decision_pending", "[{tool}] 已被拦下，正在等用户决定如何处理，不能先执行其他写操作"),
    WRITE_OUT_OF_SCOPE("model.write.out_of_scope", "[{tool}] 是步骤「{node}」的完成目标，由该步骤执行"),

    FINGERPRINT_TRIP("model.fingerprint.trip", "已连续用相同参数调用 [{tool}]，本节点已终止"),

    GUARD_UNAVAILABLE("model.guard.unavailable", "调用前检查暂时不可用，本次调用未执行"),
    GUARD_NOTICE("model.guard.notice", "注意：{message}（已执行，回复用户时一并说明）"),

    CATALOG_DENIED("model.catalog.denied", "工具 [{tool}] 不在本节点可用工具中"),

    BUSINESS_EMPTY_BODY("model.business.empty_body", "业务失败：响应体为空"),
    BUSINESS_FAILED("model.business.failed", "业务失败，业务系统返回：{message}"),
    BUSINESS_FAILED_CODE("model.business.failed_code", "业务失败 [{code}]，业务系统返回：{message}"),
    MCP_TOOL_FAILED("model.mcp.failed", "工具执行出错，工具返回：{message}"),
    CAPABILITY_FAILED("model.capability.failed", "能力工具执行出错"),

    NEXT_FIX_ARGS("model.next.fix_args", "按工具参数说明修正入参后再调用"),
    MALFORMED_CALL("model.malformed_call", "上一轮没有形成有效的工具调用：工具调用被写进了正文，或调用了当前不可用的工具。只能调用本轮工具列表中的工具，并用原生工具调用发起，不要在正文中书写调用。"),
    MALFORMED_CALL_LAST("model.malformed_call_last", "最近一次工具返回：{message}。请按其中的下一步执行。"),
    NEXT_USE_TOOLS("model.next.use_tools", "上一轮没有发起工具调用。请直接调用工具：完成用 builtin_node_finish，追问用 builtin_node_follow_up，失败用 builtin_node_fail；不要在正文中写伪工具调用。"),
    FOLLOW_UP_NO_BASIS("model.follow_up.no_basis", "没有待补参数，也不在查询为空、业务失败或返回多条候选之后"),
    FOLLOW_UP_FIELDS_INVALID("model.follow_up.fields_invalid", "参数 [{fields}] 既不能由用户提供，也没有可供选择的查询结果"),
    NEXT_FOLLOW_UP("model.next.follow_up", "写操作直接调用写工具，确认由平台审批完成；只有缺少只能由用户提供的参数时才追问，并在 expectedFields 填写工具参数名"),
    DELEGATE_CATALOG("model.delegate.catalog", "需要另一个技能先完成一个独立的前置步骤时调用 builtin_node_delegate。可委派的技能：\n{skills}"),
    DELEGATE_SKILL("model.delegate.skill", "- {key}：{desc}"),
    NEXT_USE_ANSWER("model.next.use_answer", "按用户的回答继续，不要重复追问"),
    NEXT_FILL_ARGS("model.next.fill_args", "补齐后再调用；无法补齐时调用 builtin_node_follow_up 询问用户，或调用 builtin_node_fail 说明原因"),
    NEXT_CALL_TOOL("model.next.call_tool", "先调用 [{tool}] 查到该值，再用查到的值调用本工具"),
    NEXT_ASK_USER("model.next.ask_user", "调用 builtin_node_follow_up 向用户询问"),
    NEXT_ASK_OR_FAIL("model.next.ask_or_fail", "调用 builtin_node_follow_up 询问用户，或调用 builtin_node_fail 说明原因"),
    NEXT_ALIGN_ROWS("model.next.align_rows", "按查询结果逐条组织数组后再调用"),
    NEXT_FAIL("model.next.fail", "调用 builtin_node_fail 说明原因"),
    NEXT_STOPPED("model.next.stopped", "本节点已终止，无需再调用工具"),
    NEXT_CATALOG("model.next.catalog", "只调用 tools 中提供的工具"),
    NEXT_APPROVAL("model.next.approval", "调用 builtin_node_approval 申请批准：summary 用一句话说明将要做的事"),
    NEXT_APPROVED_FAILED("model.next.approved_failed", "用户已批准的写操作执行失败：用 builtin_node_follow_up 向用户说明失败原因并询问如何处理（如修改后重试或放弃）；用户不再继续时调用 builtin_node_fail 说明原因；不要自行改用其它写操作补救"),
    NEXT_WAIT_WRITE("model.next.wait_write", "不要重复调用该写工具；先用查询工具确认结果，无法确认时调用 builtin_node_fail 说明原因"),
    NEXT_BUSINESS("model.next.business", "根据失败原因修正参数后再调用；无法修正时调用 builtin_node_follow_up 询问用户，或调用 builtin_node_fail 说明原因"),
    NEXT_CAPABILITY_FALLBACK("model.next.capability_fallback", "换一种方式或说明无法完成"),
    NEXT_RETRY("model.next.retry", "可再调用一次；仍失败则调用 builtin_node_fail 说明原因"),
    NEXT_TIMEOUT("model.next.timeout", "写操作不要重复调用，先用查询工具确认是否已生效；读操作可再调用一次；仍失败则调用 builtin_node_fail 说明原因"),
    NEXT_OUTPUT_KEY("model.next.output_key", "key 只能取契约声明的产出：{keys}"),
    NEXT_OUTPUT_SOURCE_TYPE("model.next.output_source_type", "sourceType 取以下之一：{types}"),
    NEXT_OUTPUT_SOURCE_REF("model.next.output_source_ref", "sourceRef 填来源对象 ID（工具结果的证据 ID 或用户消息 ID）"),
    NEXT_OUTPUT_VALUE("model.next.output_value", "value 须与来源中 sourcePath 指向的内容完全一致，不能裁剪或改写；可先用 builtin_evidence_read 查看证据原文"),
    NEXT_OUTPUT_CONST("model.next.output_const", "value 须与契约常量一致"),
    NEXT_OUTPUT_OPTIONAL("model.next.output_optional", "该产出非必填，也可以不写，直接调用 builtin_node_finish"),
    NEXT_STATE_KEY("model.next.state_key", "换一个未被保留的便签键"),
    NEXT_EVIDENCE_ID("model.next.evidence_id", "evidenceId 填工具结果中返回的证据 ID"),
    NEXT_EVIDENCE_PATH("model.next.evidence_path", "path 用点号与下标定位，留空表示整份；这条路径不存在或下标越界时换一条"),
    EVIDENCE_READ("model.evidence.read", "完整数据可用 builtin_evidence_read 按 path 分页读取"),
    EVIDENCE_READ_MARK("model.evidence.read_mark", "已读取 {evidenceId} 的 {path}[{offset}..{end})，需要时重新读取"),
    EVIDENCE_READ_VALUE_MARK("model.evidence.read_value_mark", "已读取 {evidenceId} 的 {path}，需要时重新读取"),
    EVIDENCE_READ_WHOLE("model.evidence.read_whole", "整份"),
    TEXT_CLIPPED("model.evidence.text_clipped", "{text}…（已截短，原文 {length} 字，需要原文时按 path 单独读取）"),
    HISTORY_TEXT_OMITTED("model.history.text_omitted", "（较早的说明文字已省略）"),
    HISTORY_CALL_OMITTED("model.history.call_omitted", "较早调用 {tool} 的结果已省略"),
    PRIOR_OMITTED("model.prior.omitted", "较早任务的数据，需要时重新查询"),
    BRIEF_TRUNCATED("model.brief.truncated", "…"),
    NEXT_DELEGATE("model.next.delegate", "skillKey 只能取可委派的技能：{skills}；没有合适的技能时调用 builtin_node_fail 说明原因"),
    NEXT_FINISH_SCOPE("model.next.finish_scope", "不要调用该写工具；按 objective 完成本节点后调用 builtin_node_finish"),
    NEXT_NO_DELEGATE("model.next.no_delegate", "不要再委派；直接完成本节点，或调用 builtin_node_fail 说明原因"),
    NEXT_CALL_WRITE("model.next.call_write", "先直接调用写工具，被拦下要求确认后再调用 builtin_node_approval"),
    NEXT_FINISH("model.next.finish", "调用 builtin_node_finish 结束本节点"),
    NEXT_FINISH_TABLE("model.next.finish_table", "修正 tables 后重新调用 builtin_node_finish：每条须引用本节点或上游可达证据，path 取到数组或对象，条数不超过上限"),
    NEXT_FINISH_TABLE_COUNT("model.next.finish_table_count", "tables 条数超过上限，删减后重新调用 builtin_node_finish"),
    NEXT_FINISH_TABLE_EVIDENCE("model.next.finish_table_evidence", "evidenceId 须填写本节点或上游可达证据后重新调用 builtin_node_finish"),
    NEXT_FINISH_TABLE_REACHABLE("model.next.finish_table_reachable", "evidenceId 须为本节点或上游可达证据，修正后重新调用 builtin_node_finish"),
    NEXT_FINISH_TABLE_COLUMNS("model.next.finish_table_columns", "columns 至少填一列，field 从以下字段中选取：{fields}；修正后重新调用 builtin_node_finish"),
    NEXT_FINISH_TABLE_PATH("model.next.finish_table_path", "path 须取到数组或对象，修正后重新调用 builtin_node_finish"),
    NEXT_DIALOGUE_SEARCH("model.next.dialogue_search", "keywords 以空格分隔且每个至少两个字，scope 取 CONVERSATION 或 MINE，日期用 yyyy-MM-dd，page 从 1 开始"),
    DIALOGUE_RECALL_NOTE("model.dialogue.recall_note", "历史对话，仅用于理解上下文；业务数据以本轮重新查询为准"),
    DIALOGUE_SEARCH_MARK("model.dialogue.search_mark", "已检索历史对话：{keywords}，范围 {scope}，第 {page} 页，需要时重新检索"),
    NEXT_DECISION("model.next.decision", "不要执行其他写操作，也不要直接失败；调用 builtin_node_follow_up 向用户说明被拦下的全部原因，由用户决定如何处理"),
    NEXT_LOOKUP("model.next.lookup", "先按 [{tool}] 被拦下时的提示完成查询，再重新调用 [{tool}]"),
    NEXT_SKIP("model.next.skip", "先查询确认该写操作是否需要执行；需要执行就调用写工具"),

    ARG_KEY_BLANK("model.arg.key_blank", "key 为空"),
    ARG_SKILL_KEY_BLANK("model.arg.skill_key_blank", "skillKey 为空"),
    ARG_EVIDENCE_ID_BLANK("model.arg.evidence_id_blank", "evidenceId 为空"),
    ARG_EVIDENCE_ID_UNREACHABLE("model.arg.evidence_id_unreachable", "evidenceId 不可达"),
    ARG_PATH_MISSING("model.arg.path_missing", "path 不存在"),
    ARG_OFFSET_OUT_OF_RANGE("model.arg.offset_out_of_range", "offset 越界"),
    ARG_SOURCE_TYPE_BLANK("model.arg.source_type_blank", "sourceType 为空"),
    ARG_SOURCE_TYPE_UNKNOWN("model.arg.source_type_unknown", "来源类型 [{type}] 不存在"),
    DELEGATE_DEPTH_EXCEEDED("model.delegate.depth_exceeded", "委派层级已达上限"),

    OUTPUT_MODEL_SOURCE_FORBIDDEN("model.output.model_source_forbidden", "outputs.{key} 不能以 MODEL 作为来源"),
    OUTPUT_SOURCE_REF_MISSING("model.output.source_ref_missing", "outputs.{key} 缺少 sourceRef"),
    OUTPUT_VALUE_MISSING("model.output.value_missing", "outputs.{key} 缺少值"),
    OUTPUT_VALUE_MISMATCH("model.output.value_mismatch", "outputs.{key} 的值与来源 {type} [{ref}] {path} 处的内容不一致"),
    OUTPUT_SOURCE_TYPE_REJECTED("model.output.source_type_rejected", "outputs.{key} 不接受 {type} 来源"),
    OUTPUT_CONST_MISMATCH("model.output.const_mismatch", "outputs.{key} 与契约常量不一致"),
    OUTPUT_CONTRACT_UNDECLARED("model.output.contract_undeclared", "outputs.{key} 未在契约中声明，不能以 CONTRACT 作为来源"),
    NEXT_WITH_OPTIONAL("model.next.with_optional", "{next}；{optional}"),

    SHAPE_MORE_FIELDS("model.shape.more_fields", "另有 {count} 个字段"),
    OBSERVATION_WITH_NEXT("model.observation.with_next", "{reason}。下一步：{next}"),
    OBSERVATION_TRAILING("model.observation.trailing", "。.；;，,"),

    FINISH_REJECTED("model.finish.rejected", "FINISH 被拒绝"),
    FINISH_MISSING_OUTPUT("model.finish.missing_output", "FINISH 缺少 output。须补齐产出后再 finish，或 follow_up / fail。"),
    FINISH_OPEN_EVIDENCE("model.finish.open_evidence", "存在未收口证据，不能 finish。"),
    FINISH_NEED_TARGET("model.finish.need_target", "须先成功调用 {tool} 后再 finish；查询结果表明该写操作不需要执行时，调用 builtin_node_skip 并说明原因。"),
    SKIP_NO_TARGET("model.skip.no_target", "本节点没有写操作目标"),
    SKIP_TARGET_DONE("model.skip.target_done", "目标写操作已成功"),
    SKIP_NO_BASIS("model.skip.no_basis", "没有成功且非空的查询结果，无法说明该写操作不需要执行"),
    FINISH_NEED_BUSINESS("model.finish.need_business", "须至少成功调用一次业务工具后再 finish。"),
    FINISH_OUTPUT_REQUIRED("model.finish.output_required", "必填 outputs.{key} 尚未写入"),
    FINISH_OUTPUT_SOURCE_TYPE("model.finish.output_source_type", "outputs.{key} 来源类型不被允许"),
    FINISH_OUTPUT_CONST("model.finish.output_const", "outputs.{key} 与契约常量不一致"),
    FINISH_OUTPUT_SOURCE("model.finish.output_source", "outputs.{key} 来源校验未通过"),

    SKIP_NODE_EXITED("model.skip.node_exited", "本波因节点已退出未执行"),
    SKIP_FINISH_REJECTED("model.skip.finish_rejected", "本波因 finish 被拒未执行"),
    SKIP_PREVIOUS_FAILED("model.skip.previous_failed", "本波因前序工具未成功未执行"),

    PHASE_OUTPUTS_DONE("model.phase.outputs_done", "必填 outputs 已写齐"),
    PHASE_OUTPUTS_MISSING("model.phase.outputs_missing", "必填 outputs 尚未写入：{keys}"),
    PHASE_TARGET_PENDING("model.phase.target_pending", "完成目标 {tool} 尚未成功调用"),
    PHASE_TARGET_DONE("model.phase.target_done", "完成目标 {tool} 已成功调用"),
    PHASE_WRITE_DONE("model.phase.write_done", "已完成写操作 {tool}；用户诉求如还有未完成的写操作就继续，否则调用 builtin_node_finish"),
    PHASE_JOIN("model.phase.join", "{left}；{right}"),
    JOIN_ENUMERATION_COMMA("model.join.enumeration_comma", "、"),
    TOOL_TIMED_OUT("model.tool.timed_out", "工具调用超时"),
    TOOL_UNREACHABLE("model.tool.unreachable", "工具服务连接失败"),
    TOOL_IO_BROKEN("model.tool.io_broken", "工具调用时通信中断"),
    TOOL_FAILED("model.tool.failed", "工具调用出错");

    private final String code;
    private final String zhCn;

    ModelHint(String code, String zhCn) {
        this.code = code;
        this.zhCn = zhCn;
    }

    /**
     * 文案码。
     */
    public String code() {
        return code;
    }

    /**
     * zh-CN 默认文案。
     */
    public String text() {
        return zhCn;
    }

    /**
     * 替换具名占位符 {@code {name}}。
     */
    public String text(String name, String value) {
        if (Strings.isBlank(name)) {
            return zhCn;
        }
        return zhCn.replace("{" + name + "}", Strings.defaultIfBlank(value, ""));
    }

    /**
     * 多组具名占位：{@code name, value, name, value, ...}。
     */
    public String text(String... named) {
        String out = zhCn;
        if (Objects.isNull(named) || named.length < 2) {
            return out;
        }
        for (int i = 0; i + 1 < named.length; i += 2) {
            String name = named[i];
            if (Strings.isBlank(name)) {
                continue;
            }
            out = out.replace("{" + name + "}", Strings.defaultIfBlank(named[i + 1], ""));
        }
        return out;
    }
}
