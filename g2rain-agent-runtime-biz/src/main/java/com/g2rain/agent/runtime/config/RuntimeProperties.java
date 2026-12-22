package com.g2rain.agent.runtime.config;

import com.g2rain.agent.runtime.support.trace.TraceStage;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * RuntimeProperties：Agent Runtime 配置（前缀 g2rain.agent.runtime）。
 *
 * <p>Turn（本轮）= 一次用户请求从进入到产出结果的完整处理。 含模型、MCP、规划、节点循环、GoalGate 等分段。
 *
 * @author alpha
 * @since 2026/8/21
 */
@Getter
@ConfigurationProperties(prefix = "g2rain.agent.runtime")
public class RuntimeProperties {

    /**
     * 模型网关客户端
     */
    private final Model model = new Model();

    /**
     * 模型容量：读不到模型容量时的缺省值（上下文窗口、预留输出与估算余量）
     */
    private final Capacity capacity = new Capacity();

    /**
     * MCP Registry 客户端
     */
    private final Mcp mcp = new Mcp();

    /**
     * 规划阶段
     */
    private final Plan plan = new Plan();

    /**
     * 节点内循环（ReAct）
     */
    private final React react = new React();

    /**
     * Turn 末 GoalGate
     */
    private final GoalGate goalGate = new GoalGate();

    /**
     * 热态 TTL、窗口与运维旋钮
     */
    private final State state = new State();

    /**
     * SSE 流
     */
    private final Stream stream = new Stream();

    /**
     * 会话与消息列表分页
     */
    private final Chat chat = new Chat();

    /**
     * 平台身份字段（BasePrincipal 内省 − hidden）
     */
    private final Platform platform = new Platform();

    /**
     * 链路轨迹日志
     */
    private final Tracing trace = new Tracing();

    /**
     * 回复附件上限。
     */
    private final AttachmentLimits attachment = new AttachmentLimits();

    /**
     * 用户入站媒体附件：条数与图片大小上限。
     */
    private final Media media = new Media();

    /**
     * 定时任务：人数上限、间隔、宽限、扫尾与未读条数。
     */
    private final Schedule schedule = new Schedule();

    /**
     * 缺省时区（IANA，如 {@code Asia/Shanghai}）。请求未带 timeZone 或不合法时使用。缺省为服务器时区。
     */
    @Setter
    private String timeZone = ZoneId.systemDefault().getId();

    /**
     * 模型调用：端点与超时、重试。
     */
    @Getter
    @Setter
    public static class Model {

        /**
         * 模型服务端点（lb:// 或 http(s)）；修改后需重启服务
         */
        private String endpoint = "lb://g2rain-model-nexus";

        /**
         * 连接超时（毫秒）；修改后需重启服务
         */
        private int connectTimeoutMs = 3000;

        /**
         * 读超时（毫秒）；0=不限；修改后需重启服务
         */
        private int readTimeoutMs = 0;

        /**
         * 最大重试次数
         */
        private int maxRetries = 2;

        /**
         * 5xx 与连接失败重试的退避间隔（毫秒）
         */
        private long retryBackoffMs = 500;

        /**
         * 采样温度；请求未设置时由网关填入。
         */
        private double temperature = 0;

        /**
         * 上下文过长时按新窗口重装提示词的重试次数（不含首次）。
         */
        private int overflowRetries = 1;
    }

    /**
     * 模型容量：读不到模型容量时的缺省值，供 token 预算和调用前估算使用。
     */
    @Getter
    @Setter
    public static class Capacity {

        /**
         * 上下文窗口的 token 数。
         *
         * <p>优先用会话内该模型响应头写入的容量；读不到或为空时回落到本项。
         */
        private int contextWindowTokens = 64000;

        /**
         * 预留给模型输出的最小 token 数。
         *
         * <p>有模型 {@code maxTokens} 时取 {@code min(maxTokens, 本项)}；读不到或为空时用本项。
         * 从上下文窗口里先扣掉这部分，避免输入把输出空间挤满。
         */
        private int reservedOutputTokens = 4000;

        /**
         * token 估算余量。
         *
         * <p>分词结果相对实际上送的 token 可能偏少。计数时按 {@code ceil(估算值 × (1 + estimateMargin))} 放大，
         * 缺省 {@code 0.1} 即在估算值上再留一成。
         */
        private double estimateMargin = 0.1;
    }

    /**
     * MCP 调用：Registry 端点、路径与超时、重试。
     */
    @Getter
    @Setter
    public static class Mcp {

        /**
         * MCP Registry 端点；修改后需重启服务
         */
        private String endpoint = "lb://g2rain-mcp-registry";

        /**
         * MCP HTTP 路径；修改后需重启服务
         */
        private String path = "/mcp";

        /**
         * 连接超时（毫秒）；修改后需重启服务
         */
        private int connectTimeoutMs = 3000;

        /**
         * 读超时（毫秒）：等工具返回的兜底上限，防止业务接口挂起时整轮卡住；超时按工具超时处理（写操作结果不确定，转回查）；修改后需重启服务
         */
        private int readTimeoutMs = 300000;

        /**
         * listTools 建连失败额外重试次数（不含首次）；callTool 不重试
         */
        private int maxRetries = 2;
    }

    /**
     * 规划：候选技能上限等。
     */
    @Setter
    @Getter
    public static class Plan {

        /**
         * 候选技能最大条数
         */
        private int maxCandidates = 32;

        /**
         * 意图目录：单 Agent 写入条数上限
         */
        private int maxSkillsPerAgent = 8;

        /**
         * 意图目录：整轮技能条数上限
         */
        private int maxSkillsTotal = 48;

        /**
         * 任务图单轮调度步数上限；与节点内 {@code react.max-rounds} 无关，超出时任务按失败收口
         */
        private int maxGraphSteps = 256;

        /**
         * 为缺失 input 补前置节点的最大扫描轮数
         */
        private int maxExpandRounds = 8;
    }

    /**
     * 数据块、节点历史、输出三份 token 预算的比例。三项之和为 0 或任一项为负时启动失败。
     */
    @Getter
    @Setter
    public static class BudgetRatio {

        /**
         * 数据块份额，缺省 3。
         */
        private int data = 3;

        /**
         * 节点历史份额，缺省 5。
         */
        private int history = 5;

        /**
         * 输出份额，缺省 2。
         */
        private int output = 2;
    }

    /**
     * 节点内循环：轮次、无进展、token 预算与开关。
     */
    @Getter
    @Setter
    public static class React {

        /**
         * 单节点最大轮次
         */
        private int maxRounds = 32;

        /**
         * 连续无进展轮次上限
         */
        private int maxNoProgressRounds = 3;

        /**
         * finish 的 tables 最多条数
         */
        private int finishTablesMax = 3;

        /**
         * 列表直接写进结论的最大条数；超过时用表格附件展示
         */
        private int listInlineMax = 20;

        /**
         * 数据块、节点历史、输出三份 token 预算的比例。
         */
        private final BudgetRatio budgetRatio = new BudgetRatio();

        /**
         * 历史编辑时从末尾保留的轮数，这些轮次的工具结果和说明文字不动。
         */
        private int historyKeepRounds = 2;

        /**
         * 上游证据单条写入提示的 token 上限；超出后按预览字符预算保结构裁剪。
         */
        private int upstreamItemMaxTokens = 400;

        /**
         * 投影块内单值超过此字符数则改摘要，不截半截 JSON
         */
        private int valueSummaryMaxChars = 256;

        /**
         * 写入 Observation 的业务错误文案上限（字符）
         */
        private int observationErrorMaxChars = 2048;

        /**
         * 工具成功结果原样给模型的 token 上限；超出时改为证据视图，完整报文仍留在证据中
         */
        private int observationMaxTokens = 2000;

        /**
         * 证据视图里结构摘要的展开层数
         */
        private int shapeMaxDepth = 3;

        /**
         * 结构摘要里单个对象最多列出的字段数
         */
        private int shapeMaxFields = 30;

        /**
         * 证据视图预览的字符预算
         */
        private int previewMaxChars = 2000;

        /**
         * 回读数组时缺省的每页条数
         */
        private int evidenceReadPageSize = 20;

        /**
         * 回读数组时每页条数上限
         */
        private int evidenceReadMaxRows = 100;

        /**
         * 回读数组一页放不下时，条目中单个文本保留的字符数；放得下的页不截短
         */
        private int evidenceReadTextMaxChars = 100;

        /**
         * 数据块省略条目里列出的证据 id 上限
         */
        private int omittedRefsMax = 20;

        /**
         * 工具摘要上限：流式 resultBrief、EvidenceHead.argsBrief / resultBrief（字符）
         */
        private int briefMaxChars = 200;

        /**
         * 同工具同入参连续成功次数达此值则熔断节点
         */
        private int fingerprintTripLimit = 3;
    }

    /**
     * GoalGate：开关与证据包上限。
     */
    @Getter
    @Setter
    public static class GoalGate {

        /**
         * 是否启用模型核验；关闭时直接拼接节点结论
         */
        private boolean enabled = true;

        /**
         * 写入模型提示时单段截断上限
         */
        private int promptMaxChars = 500;

        /**
         * 证据包节点摘要条数上限
         */
        private int nodeSummariesMax = 12;

        /**
         * 证据包对话尾取样条数
         */
        private int dialogueTail = 6;

        /**
         * 每个节点带入的成功调用摘要条数上限（取最近的）
         */
        private int evidencePerNodeMax = 5;
    }

    /**
     * 热态 TTL、窗口大小和运行参数。
     */
    @Getter
    @Setter
    public static class State {

        /**
         * 会话 key TTL
         */
        private Duration conversationTtl = Duration.ofDays(7);

        /**
         * 运行中任务组 TTL
         */
        private Duration taskTtlRunning = Duration.ofHours(24);

        /**
         * 挂起任务组 TTL
         */
        private Duration taskTtlSuspended = Duration.ofHours(2);

        /**
         * 哨兵比同组其它 key 短的间隔
         */
        private Duration sentinelGap = Duration.ofMinutes(10);

        /**
         * 证据报文内联上限（字节）
         */
        private int payloadInlineMaxBytes = 524288;

        /**
         * 节点 DONE 且无委派等待时，Redis 报文 TTL；{@link Duration#ZERO} 表示直接删除 Redis 副本
         */
        private Duration payloadDoneTtl = Duration.ofHours(1);

        /**
         * 节点 space 单字段上限（字节）
         */
        private int spaceFieldMaxBytes = 65536;

        /**
         * 用户单条输入上限（字符）；超出直接拒绝本轮请求，不截断
         */
        private int userInputMaxChars = 20000;

        /**
         * 会话对话保留条数
         */
        private int dialogueMax = 60;

        /**
         * 边界之后的原文超过该 token 数才滚动摘要
         */
        private int dialogueSummaryTriggerTokens = 6000;

        /**
         * 摘要后仍保留的最近完整轮数
         */
        private int dialogueKeepTurns = 6;

        /**
         * 摘要正文的 token 上限，写进提示词；不下发 max_tokens
         */
        private int dialogueSummaryMaxTokens = 1000;

        /**
         * 摘要超过 token 上限的倍数则放弃本次，不压缩原文
         */
        private double dialogueSummaryOverflowRatio = 1.5;

        /**
         * 历史对话检索的页大小
         */
        private int dialogueSearchPageSize = 10;

        /**
         * 历史对话检索摘录的字符数
         */
        private int dialogueSearchSnippetChars = 300;

        /**
         * 单个关键词的最少字数，与 MySQL {@code ngram_token_size} 保持一致
         */
        private int dialogueSearchMinKeywordChars = 2;

        /**
         * 已结束任务记录保留条数
         */
        private int recordsMax = 20;

        /**
         * 每个节点保留的无证据动作条数（内置工具调用、被拒或推迟的调用、用户确认或拒绝）
         */
        private int nodeActionsMax = 50;

        /**
         * 无证据动作说明的字符上限
         */
        private int nodeActionMaxChars = 2048;

        /**
         * 实体索引上限
         */
        private int entitiesMax = 200;

        /**
         * Prior 最多带入的任务记录数
         */
        private int priorTasksMax = 5;

        /**
         * Prior 最多带入的实体数
         */
        private int priorEntitiesMax = 10;

        /**
         * 意图分类读取的对话窗口条数
         */
        private int dialogueIntentLimit = 12;

        /**
         * 任务目标摘要写入上限（字符）
         */
        private int goalSummaryMax = 2000;

        /**
         * 单次 flush JSON 上限（字节）
         */
        private int flushMaxBytes = 1048576;

        /**
         * APPROVAL 超过此时长须重新查询再确认
         */
        private Duration reconfirmAfter = Duration.ofHours(24);

        /**
         * 委派深度上限
         */
        private int delegateMaxDepth = 2;

        /**
         * 允许契约显式 confirm=false 的 WRITE 工具白名单
         */
        private Set<String> writeConfirmBypassTools = new LinkedHashSet<>();
    }

    /**
     * SSE：超时、心跳、事件日志与续传轮询。
     */
    @Getter
    @Setter
    public static class Stream {

        /**
         * 单条 SSE 流最长存活；0 = 不超时，由收口 complete
         */
        private Duration timeout = Duration.ZERO;

        /**
         * 无其它事件时心跳间隔
         */
        private Duration pingInterval = Duration.ofSeconds(15);

        /**
         * 单轮事件 Stream 条数上限（{@code XADD MAXLEN ~}）
         */
        private int maxLen = 2000;

        /**
         * 写入 RESULT 后事件日志保留时长
         */
        private Duration retention = Duration.ofMinutes(10);

        /**
         * 事件日志与活动轮次的安全过期时间（兜住未写出 RESULT 的宕机）
         */
        private Duration maxLifetime = Duration.ofHours(2);

        /**
         * 续传跟随时轮询间隔
         */
        private Duration pollInterval = Duration.ofMillis(500);
    }

    /**
     * 对话客户端会话列表与消息的游标分页。
     */
    @Getter
    @Setter
    public static class Chat {

        /**
         * 会话列表每批条数缺省值
         */
        private int conversationPageSize = 20;

        /**
         * 会话消息每批条数缺省值
         */
        private int messagePageSize = 30;

        /**
         * 客户端传入 {@code size} 的上限
         */
        private int maxPageSize = 100;
    }

    /**
     * 平台身份：从 {@code BasePrincipal} 内省，只开放 exposed 白名单内的属性。
     */
    @Getter
    @Setter
    public static class Platform {

        /**
         * 对外开放的属性名（白名单）：只有列出的属性进入 prompt / from / PLATFORM 校验；身份类新增属性默认不开放
         */
        private Set<String> exposed = new LinkedHashSet<>(Set.of(
            "userId", "memberId", "name", "organId", "organName", "organType", "deptPath"
        ));
    }

    /**
     * 定时任务执行与扫尾参数。
     */
    @Getter
    @Setter
    public static class Schedule {

        /**
         * 每人 ACTIVE + PAUSED 任务数上限
         */
        private int maxTasksPerUser = 20;

        /**
         * 周期任务相邻两次执行的最小间隔（后端兜底）
         */
        private Duration minInterval = Duration.ofHours(1);

        /**
         * 补跑宽限期；超过则记为 MISSED
         */
        private Duration misfireGrace = Duration.ofMinutes(10);

        /**
         * RUNNING 超过此时长即判挂死
         */
        private Duration runTimeout = Duration.ofMinutes(30);

        /**
         * 最近连续失败达到即自动暂停
         */
        private int maxConsecutiveFailures = 3;

        /**
         * 执行记录保留期
         */
        private Duration runRetention = Duration.ofDays(90);

        /**
         * 扫尾作业间隔
         */
        private Duration sweepInterval = Duration.ofMinutes(5);

        /**
         * 未读执行记录一次最多返回条数
         */
        private int unreadMax = 100;
    }

    /**
     * 回复附件：本轮数量与单附件字符上限。
     */
    @Getter
    @Setter
    public static class AttachmentLimits {

        /**
         * 本轮最多附件条数
         */
        private int maxPerTurn = 5;

        /**
         * 单个附件 content 最大字符数
         */
        private int maxChars = 500000;

        /**
         * 单张表写入附件的最大行数；超出后只保留前若干行，total 仍为真实行数
         */
        private int tableRowsMax = 1000;
    }

    /**
     * 用户入站媒体与生成：对话附件上限、每轮生成上限、视频超时与轮询。
     */
    @Getter
    @Setter
    public static class Media {

        /**
         * 单轮最多附件数
         */
        private int maxAttachmentsPerTurn = 4;

        /**
         * 单张图片最大字节数；视频不按此项校验
         */
        private DataSize maxImageSize = DataSize.ofMegabytes(10);

        /**
         * 本轮最多生成图片张数
         */
        private int imageMaxPerTurn = 4;

        /**
         * 本轮最多提交视频条数
         */
        private int videoMaxPerTurn = 1;

        /**
         * 视频生成任务超时；超过则标为失败
         */
        private Duration videoTimeout = Duration.ofMinutes(30);

        /**
         * 后台轮询 {@code GENERATING} 记录的间隔
         */
        private Duration pollInterval = Duration.ofSeconds(15);

        /**
         * 每次轮询最多处理的 {@code GENERATING} 条数
         */
        private int pollBatchSize = 20;
    }

    /**
     * 链路轨迹日志：总开关、开启的环节、大模型调用内容的输出策略。
     */
    @Getter
    @Setter
    public static class Tracing {

        /**
         * 总开关
         */
        private boolean enabled = true;

        /**
         * 开启的环节；默认全部
         */
        private Set<TraceStage> stages = EnumSet.allOf(TraceStage.class);

        /**
         * 大模型调用内容
         */
        private final ModelTrace model = new ModelTrace();

        /**
         * 大模型调用内容的输出策略与截断上限。
         */
        @Getter
        @Setter
        public static class ModelTrace {

            /**
             * 何时输出完整请求与响应
             */
            private Payload payload = Payload.ABNORMAL;

            /**
             * 完整内容中请求、响应各自的字符数上限
             */
            private int maxChars = 4000;
        }

        /**
         * 大模型完整请求与响应的输出时机。
         */
        public enum Payload {

            /**
             * 从不输出
             */
            NONE,

            /**
             * 空响应、输出被截断或调用异常时输出
             */
            ABNORMAL,

            /**
             * 每次调用都输出
             */
            ALL
        }
    }
}
