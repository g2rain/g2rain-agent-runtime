package com.g2rain.agent.runtime.enums;


import com.g2rain.common.exception.ErrorCode;
import com.g2rain.common.exception.ErrorKind;

/**
 * Agent Runtime 领域错误码枚举，承载本模块特有的业务异常语义。
 *
 * <p><b>Pipeline 位置</b>：贯穿 Turn 全链路（entry → react → finalize），由工具守卫、
 * 任务记忆写入、控流工具与出站依赖在各阶段抛出。
 *
 * <p><b>读写方</b>：biz 层引擎在异常路径写入；API 模块对外暴露码表供调用方识别与国际化。
 *
 * <p>例如按名调度工具未命中 → {@link #TOOL_NOT_FOUND}；model-nexus 超时 → {@link #DEPENDENCY_UNAVAILABLE}。
 *
 * @author alpha
 * @since 2026/8/21
 */
public enum RuntimeErrorCode implements ErrorCode {

    /**
     * 工具不存在（回调表未命中）。
     */
    TOOL_NOT_FOUND("agent_runtime.40401", ErrorKind.NOT_FOUND, "工具不存在：{0:toolName}"),

    MCP_TOOL_ERROR("agent_runtime.40003", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    TOOL_BUSINESS_FAILED("agent_runtime.40004", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    MCP_INVALID_PARAMS("agent_runtime.40014", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    MCP_RPC_ERROR("agent_runtime.40015", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    TOOL_TIMEOUT("agent_runtime.40016", ErrorKind.TIMEOUT, "{0:message}"),

    TOOL_UNREACHABLE("agent_runtime.40017", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    TOOL_IO_ERROR("agent_runtime.40018", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    TOOL_NON_JSON("agent_runtime.40019", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    /**
     * 调用层未知异常兜底（写工具记 UNKNOWN）。
     */
    TOOL_ERROR("agent_runtime.40029", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    ARG_JSON_INVALID("agent_runtime.40020", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    ARG_REJECTED("agent_runtime.40032", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    PARAM_PROVENANCE_FAIL("agent_runtime.40022", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    PARAM_PROVENANCE_CALL_TOOL("agent_runtime.40023", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    PARAM_PROVENANCE_ASK_USER("agent_runtime.40024", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    PARAM_PROVENANCE_REJECTED("agent_runtime.40025", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    FINGERPRINT_TRIP("agent_runtime.40026", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    CATALOG_DENIED("agent_runtime.40027", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    STATE_KEY_RESERVED("agent_runtime.40028", ErrorKind.INVALID_ARGUMENT, "禁止写入保留键：{0:key}"),

    /**
     * 写操作结果待确认 / 进行中，勿重复调用。
     */
    WRITE_PENDING_VERIFY("agent_runtime.40030", ErrorKind.CONFLICT, "该写操作结果待确认，请等待回查，不要重复调用"),

    /**
     * 写操作已有进行中的同幂等键调用。
     */
    WRITE_IN_FLIGHT("agent_runtime.40031", ErrorKind.CONFLICT, "该写操作进行中，请勿重复调用"),

    /**
     * 控流工具缺少执行上下文。
     *
     * <p>{@code builtin_node_finish} / {@code follow_up} 等必须经 {@code ToolExecutionContext} 调用。
     */
    TOOL_EXECUTION_CONTEXT_REQUIRED("agent_runtime.40005", ErrorKind.INVALID_ARGUMENT, "控流工具缺少执行上下文：{0:toolName}"),

    /**
     * 节点已不在运行中，拒绝再次控流。
     */
    NODE_NOT_RUNNING("agent_runtime.40901", ErrorKind.CONFLICT, "节点不在运行中，拒绝控流：{0:nodeStatus}"),

    /**
     * 内置工具入参不合法。
     */
    BUILTIN_BAD_ARGS("agent_runtime.40007", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    /**
     * 续跑动作不在挂起允许列表中。
     */
    RESUME_ACTION_NOT_ALLOWED("agent_runtime.40902", ErrorKind.CONFLICT, "不允许的续跑动作：{0:action}"),

    /**
     * 打开任务缺少 taskId。
     */
    OPEN_TASK_TASK_ID_REQUIRED("agent_runtime.40008", ErrorKind.INVALID_ARGUMENT, "openTask 缺少 taskId"),

    /**
     * 打开任务元数据版本冲突（CAS 失败）。
     */
    OPEN_TASK_VERSION_CONFLICT("agent_runtime.40903", ErrorKind.CONFLICT, "openTask 版本冲突：{0:taskId}"),

    /**
     * 依赖不可用。
     *
     * <p>出站依赖超时、重试耗尽或服务不可达（如 model-nexus）。
     */
    DEPENDENCY_UNAVAILABLE("agent_runtime.50003", ErrorKind.UNAVAILABLE, "依赖不可用：{0:dependency}"),

    /**
     * 模型服务额度不足（上游 402 / insufficient_quota / billing_error）。
     */
    MODEL_QUOTA("agent_runtime.40201", ErrorKind.QUOTA_EXCEEDED, "{0:message}"),

    /**
     * 模型访问密钥无效或无权限（上游 401 / 403）。
     */
    MODEL_AUTH("agent_runtime.40101", ErrorKind.UNAUTHENTICATED, "{0:message}"),

    /**
     * 请求内容或参数不符合模型要求（上游其余 4xx）。
     */
    MODEL_PARAM("agent_runtime.40033", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    /**
     * 模型未配置或未启用（model-nexus 平台错误，如 404 资源不存在）。
     */
    MODEL_CONFIG("agent_runtime.40034", ErrorKind.INVALID_ARGUMENT, "{0:message}"),

    /**
     * 本次输入超过了模型的上下文长度。
     */
    MODEL_CONTEXT_OVERFLOW("agent_runtime.40035", ErrorKind.INVALID_ARGUMENT, "本次输入超过了模型的上下文长度"),

    /**
     * finish 的 tables 不合法：条数超限、证据不可达，或路径不是数组或对象。
     */
    FINISH_TABLE_INVALID("agent_runtime.40036", ErrorKind.INVALID_ARGUMENT, "结论引用的表格不合法：条数超限、证据不可达，或路径不是数组或对象"),

    /**
     * 历史对话检索参数不合法：关键词、范围、日期或页码。
     */
    DIALOGUE_SEARCH_INVALID("agent_runtime.40037", ErrorKind.INVALID_ARGUMENT, "历史对话检索参数不合法：关键词至少两个字且以空格分隔，范围、日期或页码不正确"),

    /**
     * 本轮附件条数已达上限。
     */
    ATTACHMENT_MAX_PER_TURN("agent_runtime.40038", ErrorKind.INVALID_ARGUMENT, "本轮附件条数已达上限：{0:limit}"),

    /**
     * 单个附件内容超过字符上限。
     */
    ATTACHMENT_MAX_CHARS("agent_runtime.40039", ErrorKind.INVALID_ARGUMENT, "单个附件内容超过字符上限：{0:limit}"),

    /**
     * 用户附件无效：查不到、类型不符或图片超限。
     */
    ATTACHMENT_INVALID("agent_runtime.40041", ErrorKind.INVALID_ARGUMENT, "附件无效"),

    /**
     * 本机构没有可用的看图或看视频模型。
     */
    MEDIA_MODEL_MISSING("agent_runtime.40042", ErrorKind.FAILED_PRECONDITION, "当前没有可用的看图（看视频）模型"),

    /**
     * 所选对话模型不支持图片或视频输入。
     */
    MODEL_INPUT_UNSUPPORTED("agent_runtime.40043", ErrorKind.FAILED_PRECONDITION, "模型不支持该输入：{0:input}"),

    /**
     * 视频生成超过截止时间。
     */
    MEDIA_GENERATION_TIMEOUT("agent_runtime.40045", ErrorKind.TIMEOUT, "视频生成超时"),

    /**
     * 视频生成上游失败。
     */
    MEDIA_GENERATION_FAILED("agent_runtime.40046", ErrorKind.INTERNAL, "视频生成失败"),

    /**
     * 模型限流（上游 429）。
     */
    MODEL_RATE_LIMIT("agent_runtime.42901", ErrorKind.RATE_LIMITED, "{0:message}"),

    /**
     * 模型响应超时（上游 504 / timeout）。
     */
    MODEL_TIMEOUT("agent_runtime.50401", ErrorKind.TIMEOUT, "{0:message}"),

    /**
     * 模型服务返回格式异常（model-nexus 502 invalid_response，如上游 200 却缺 choices）。
     */
    MODEL_RESPONSE("agent_runtime.50201", ErrorKind.INTERNAL, "{0:message}"),

    CONVERSATION_BUSY("agent_runtime.40910", ErrorKind.CONFLICT, "会话忙碌"),

    CONVERSATION_NOT_FOUND("agent_runtime.40410", ErrorKind.NOT_FOUND, "会话不存在：{0:conversationId}"),

    CONVERSATION_FORBIDDEN("agent_runtime.40310", ErrorKind.PERMISSION_DENIED, "无权访问该会话"),

    STATE_FENCED("agent_runtime.40911", ErrorKind.CONFLICT, "状态栅栏冲突"),

    STATE_WRITE_FAILED("agent_runtime.50010", ErrorKind.INTERNAL, "状态写入失败"),

    STATE_UNAVAILABLE("agent_runtime.50011", ErrorKind.UNAVAILABLE, "状态存储不可用"),

    APPROVAL_EXPIRED("agent_runtime.40912", ErrorKind.CONFLICT, "确认已过期"),

    INVALID_DEFAULT("agent_runtime.42201", ErrorKind.FAILED_PRECONDITION, "非法默认值：{0:detail}"),

    UNKNOWN_FIELD("agent_runtime.42202", ErrorKind.FAILED_PRECONDITION, "未知字段：{0:detail}"),

    MISSING_REFERENCE("agent_runtime.42203", ErrorKind.FAILED_PRECONDITION, "引用缺失：{0:detail}"),

    ILLEGAL_SOURCE("agent_runtime.42204", ErrorKind.FAILED_PRECONDITION, "非法来源：{0:detail}"),

    INVALID_EXPRESSION("agent_runtime.42205", ErrorKind.FAILED_PRECONDITION, "非法表达式：{0:detail}"),

    WRITE_CONTRACT_INCOMPLETE("agent_runtime.42206", ErrorKind.FAILED_PRECONDITION, "写工具契约不完整：{0:detail}"),

    VERIFY_NOT_READONLY("agent_runtime.42207", ErrorKind.FAILED_PRECONDITION, "verify 工具必须只读：{0:detail}"),

    SKILL_NOT_FOUND("agent_runtime.40411", ErrorKind.NOT_FOUND, "技能不存在：{0:skillKey}"),

    TARGET_TOOL_INVALID("agent_runtime.42208", ErrorKind.FAILED_PRECONDITION, "目标工具非法：{0:detail}"),

    TOOL_NOT_DECLARED("agent_runtime.42210", ErrorKind.FAILED_PRECONDITION, "工具未在契约中声明：{0:toolName}"),

    MISSING_INPUT("agent_runtime.42211", ErrorKind.FAILED_PRECONDITION, "缺少输入：{0:detail}"),

    PROVIDER_UNAVAILABLE("agent_runtime.42212", ErrorKind.FAILED_PRECONDITION, "provider 不可用：{0:detail}"),

    OUTPUT_TYPE_INVALID("agent_runtime.42213", ErrorKind.FAILED_PRECONDITION, "输出类型非法：{0:detail}"),

    OUTPUT_FIELDS_INVALID("agent_runtime.42214", ErrorKind.FAILED_PRECONDITION, "输出字段非法：{0:detail}"),

    OUTPUT_MIN_ITEMS("agent_runtime.42215", ErrorKind.FAILED_PRECONDITION, "输出条数不足：{0:detail}"),

    OUTPUT_REQUIRED_MISSING("agent_runtime.42216", ErrorKind.FAILED_PRECONDITION, "缺少必填输出：{0:detail}"),

    SHARE_WRITE_FORBIDDEN("agent_runtime.42217", ErrorKind.FAILED_PRECONDITION, "禁止写入共享值：{0:detail}"),

    SENSITIVE_VALUE_REJECTED("agent_runtime.42218", ErrorKind.FAILED_PRECONDITION, "敏感值被拒绝：{0:detail}"),

    ENTITY_SCHEMA_INVALID("agent_runtime.42219", ErrorKind.FAILED_PRECONDITION, "实体 schema 非法：{0:detail}"),

    ENTITY_ID_MISSING("agent_runtime.42220", ErrorKind.FAILED_PRECONDITION, "实体 id 缺失"),

    APPROVAL_REQUIRED("agent_runtime.42221", ErrorKind.FAILED_PRECONDITION, "需要用户确认：{0:detail}"),

    VERIFY_ARG_INVALID("agent_runtime.42222", ErrorKind.FAILED_PRECONDITION, "verify 参数非法：{0:detail}"),

    SOURCE_REJECT("agent_runtime.42223", ErrorKind.FAILED_PRECONDITION, "来源校验失败：{0:detail}"),

    ARG_CONFLICT("agent_runtime.42224", ErrorKind.INVALID_ARGUMENT, "参数冲突：{0:detail}"),

    ARG_CONDITION_NOT_MET("agent_runtime.42225", ErrorKind.FAILED_PRECONDITION, "参数条件不满足：{0:detail}"),

    MISSING_REQUIRED_ARG("agent_runtime.42226", ErrorKind.FAILED_PRECONDITION, "缺少必填参数：{0:detail}"),

    ARG_ENUM_INVALID("agent_runtime.42227", ErrorKind.FAILED_PRECONDITION, "参数枚举非法：{0:detail}"),

    MISSING_TOOL("agent_runtime.42228", ErrorKind.FAILED_PRECONDITION, "补数工具缺失：{0:detail}"),

    STALE_PRIOR_REJECTED("agent_runtime.42229", ErrorKind.FAILED_PRECONDITION, "过期前情被拒绝"),

    BUSINESS_FAILURE("agent_runtime.42230", ErrorKind.FAILED_PRECONDITION, "业务失败：{0:detail}"),

    EXTRACT_PATH_INVALID("agent_runtime.42231", ErrorKind.FAILED_PRECONDITION, "extracts.path 非法：{0:detail}"),

    TARGET_NOT_SUCCEEDED("agent_runtime.42233", ErrorKind.FAILED_PRECONDITION, "目标工具未成功：{0:detail}"),

    SHARED_VALUE_MISSING("agent_runtime.42234", ErrorKind.FAILED_PRECONDITION, "共享值缺失：{0:detail}"),

    EVIDENCE_PATH_INVALID("agent_runtime.42235", ErrorKind.FAILED_PRECONDITION, "证据路径非法：{0:detail}"),

    PLATFORM_FIELD_FORBIDDEN("agent_runtime.42236", ErrorKind.FAILED_PRECONDITION, "禁止使用平台字段：{0:detail}"),

    DELEGATE_FORBIDDEN("agent_runtime.42237", ErrorKind.FAILED_PRECONDITION, "禁止委派：{0:detail}"),

    DELEGATE_BROKEN("agent_runtime.42238", ErrorKind.FAILED_PRECONDITION, "委派链损坏：{0:detail}"),

    DELEGATE_REPEATED("agent_runtime.42239", ErrorKind.FAILED_PRECONDITION, "重复委派被拒绝：{0:detail}"),

    ASK_USER("agent_runtime.42240", ErrorKind.FAILED_PRECONDITION, "需向用户追问：{0:detail}"),

    CALL_TOOL("agent_runtime.42241", ErrorKind.FAILED_PRECONDITION, "需先调用补数工具：{0:detail}"),

    FAIL("agent_runtime.42242", ErrorKind.FAILED_PRECONDITION, "缺参失败：{0:detail}"),

    OUTPUT_PATH_INVALID("agent_runtime.42243", ErrorKind.FAILED_PRECONDITION, "输出 path 非法：{0:path}"),

    OUTPUT_WRITE_FORBIDDEN("agent_runtime.42244", ErrorKind.FAILED_PRECONDITION, "禁止写入节点正式产出：{0:path}"),

    APPROVAL_NOT_GATED("agent_runtime.42245", ErrorKind.FAILED_PRECONDITION, "没有被拦下待确认的写调用"),

    FOLLOW_UP_ANSWERED("agent_runtime.42247", ErrorKind.FAILED_PRECONDITION, "用户已回答该追问：{0:answer}"),

    FOLLOW_UP_UNGROUNDED("agent_runtime.42248", ErrorKind.FAILED_PRECONDITION, "追问没有依据：{0:detail}"),

    WRITE_OUT_OF_SCOPE("agent_runtime.42249", ErrorKind.FAILED_PRECONDITION, "写操作不在本节点范围内：{0:toolName}"),

    SKIP_UNGROUNDED("agent_runtime.42250", ErrorKind.FAILED_PRECONDITION, "跳过没有依据：{0:detail}"),

    GATED_WRITE_PENDING("agent_runtime.42251", ErrorKind.FAILED_PRECONDITION, "已有待确认的写调用 [{0:toolName}]"),

    GUARD_DENIED("agent_runtime.42252", ErrorKind.FAILED_PRECONDITION, "调用被前置条件拦下：{0:code}"),

    GUARD_LOOKUP("agent_runtime.42253", ErrorKind.FAILED_PRECONDITION, "调用前需先补查数据：{0:code}"),

    DECISION_PENDING("agent_runtime.42254", ErrorKind.FAILED_PRECONDITION, "调用被拦下，须先由用户决定如何处理 [{0:toolName}]"),

    LOOKUP_PENDING("agent_runtime.42255", ErrorKind.FAILED_PRECONDITION, "须先补查数据并重新调用 [{0:toolName}]"),

    NODE_ROUNDS_EXHAUSTED("agent_runtime.42256", ErrorKind.FAILED_PRECONDITION, "处理轮次已用完：{0:detail}"),

    NODE_STALLED("agent_runtime.42257", ErrorKind.FAILED_PRECONDITION, "连续多轮没有进展：{0:detail}"),

    NODE_DECLARED_FAILED("agent_runtime.42258", ErrorKind.FAILED_PRECONDITION, "节点声明失败：{0:detail}"),

    SKILL_UNAVAILABLE("agent_runtime.42259", ErrorKind.FAILED_PRECONDITION, "技能不可用：{0:skillKey}"),

    SKILL_NOT_OF_AGENT("agent_runtime.42260", ErrorKind.FAILED_PRECONDITION, "指定的技能不属于该数字员工：{0:skillKey}"),

    /**
     * 执行契约缺少有效的格式版本号。
     */
    CONTRACT_VERSION_INVALID("agent_runtime.42261", ErrorKind.FAILED_PRECONDITION,
        "技能「{0:skillKey}」的执行契约缺少有效的版本号，请按当前格式（{1:current}）补充"),

    /**
     * 执行契约格式版本已过时，须升级契约。
     */
    CONTRACT_VERSION_OUTDATED("agent_runtime.42262", ErrorKind.FAILED_PRECONDITION,
        "技能「{0:skillKey}」的执行契约版本 {1:version} 已过时，当前运行时要求 {2:current}，请按新格式升级执行契约"),

    /**
     * 执行契约格式版本高于当前 Runtime，须升级运行时。
     */
    CONTRACT_VERSION_AHEAD("agent_runtime.42263", ErrorKind.FAILED_PRECONDITION,
        "技能「{0:skillKey}」的执行契约版本 {1:version} 高于当前运行时支持的 {2:current}，请升级运行时"),

    GUARD_UNAVAILABLE("agent_runtime.50012", ErrorKind.UNAVAILABLE, "调用前检查不可用"),

    /**
     * 状态层内部错误：调用方违反状态层不变量，例如非写调用走了预写。
     */
    STATE_INTERNAL("agent_runtime.50013", ErrorKind.INTERNAL, "状态层内部错误：{0:detail}"),

    /**
     * 周期任务相邻执行间隔短于配置下限。
     */
    SCHEDULE_INTERVAL_TOO_SHORT("agent_runtime.40040", ErrorKind.INVALID_ARGUMENT, "执行间隔不能短于 {0:min} 分钟"),

    /**
     * 当前用户定时任务数已达上限。
     */
    SCHEDULE_LIMIT_EXCEEDED("agent_runtime.40202", ErrorKind.QUOTA_EXCEEDED, "定时任务数已达上限 {0:max}"),

    /**
     * 当前会话身份不允许创建定时任务。
     */
    SCHEDULE_SESSION_UNSUPPORTED("agent_runtime.42264", ErrorKind.FAILED_PRECONDITION, "当前身份不能创建定时任务"),

    /**
     * 指定的数字员工不存在或未启用。
     */
    SCHEDULE_AGENT_INVALID("agent_runtime.42265", ErrorKind.FAILED_PRECONDITION, "数字员工不存在或未启用"),

    /**
     * 连续失败达到上限，任务已自动暂停。
     */
    SCHEDULE_FAILURES_EXCEEDED("agent_runtime.42266", ErrorKind.FAILED_PRECONDITION, "连续失败 {0:count} 次，已自动暂停"),

    /**
     * 执行节点心跳丢失或进程中断。
     */
    SCHEDULE_RUN_INTERRUPTED("agent_runtime.50014", ErrorKind.INTERNAL, "执行节点中断"),

    /**
     * 单次执行超过配置的时长上限。
     */
    SCHEDULE_RUN_TIMEOUT("agent_runtime.50402", ErrorKind.TIMEOUT, "执行超过时长上限");

    /**
     * 错误码字符串（如 {@code agent_runtime.40401}）；由 {@link #code()} 读出供全局异常处理器消费。
     */
    private final String code;

    /**
     * 错误语义类别；由 {@link #kind()} 读出供协议映射与调用方判断。
     */
    private final ErrorKind kind;

    /**
     * 消息模板，支持 {@code {0:name}} 占位；由 {@link #messageTemplate()} 读出供国际化渲染。
     */
    private final String messageTemplate;

    RuntimeErrorCode(String code, ErrorKind kind, String messageTemplate) {
        this.code = code;
        this.kind = kind;
        this.messageTemplate = messageTemplate;
    }

    /**
     * 返回稳定错误码字符串。
     *
     * @return 如 {@code agent_runtime.40401}
     */
    @Override
    public String code() {
        return code;
    }

    /**
     * 返回带占位符的消息模板。
     *
     * @return 模板文本，占位形如 {@code {0:toolName}}
     */
    @Override
    public String messageTemplate() {
        return messageTemplate;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ErrorKind kind() {
        return kind;
    }
}
