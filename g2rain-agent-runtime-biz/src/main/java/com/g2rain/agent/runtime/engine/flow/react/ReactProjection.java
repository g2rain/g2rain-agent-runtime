package com.g2rain.agent.runtime.engine.flow.react;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.hydrate.ExecutionMode;
import com.g2rain.agent.runtime.domain.hydrate.OutputType;
import com.g2rain.agent.runtime.domain.hydrate.ShareScope;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.state.task.FailureKind;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.common.utils.Collections;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * ReAct 模型可见投影块的序列化模型。
 *
 * <p>各嵌套 record 是提示词的稳定数据结构，由 JSON 编解码器序列化后提供给模型；投影只
 * 暴露当前节点完成推理所需的摘要、契约、证据和恢复信息，不直接暴露底层存储对象。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
public final class ReactProjection {

    /**
     * 禁止实例化：只承载投影 record。
     */
    private ReactProjection() {

    }

    /**
     * 投影块标签。
     *
     * <p>标签名写进提示词的尖括号。{@link #budgeted()} 为真的块计入数据预算：证据、上游结果、依赖产出、共享值、前情等随执行增长的数据计入；
     * 目标、手册、工具目录等固定说明不计入，始终保留。{@link #trimmableFields()} 是对象块上允许逐条省略的数组字段，
     * 空列表表示只在块本身是数组时省略。超预算时的省略方向与是否先换引用由标签声明。</p>
     *
     * @author alpha
     * @since 2026/12/10
     */
    public enum BlockTag {

        /**
         * 本节点证据摘要。根数组可裁，从最早的条目开始省略。
         */
        EVIDENCE_DIGEST("evidence_digest", true, false, false),

        /**
         * 上游查询结果。根数组可裁：先从末尾换引用，仍超再从末尾省略。
         */
        UPSTREAM_EVIDENCE("upstream_evidence", true, true, true),

        /**
         * 依赖节点产出。根数组可裁，从最早的条目开始省略。
         */
        DEPENDENCY_OUTPUTS("dependency_outputs", true, false, false),

        /**
         * 共享值。按 {@code task}、{@code session} 裁，从最早的条目开始省略。
         */
        SHARED("shared", true, false, false, "task", "session"),

        /**
         * 任务前情。按 {@code tasks}、{@code entities}、{@code files} 裁，从最早的条目开始省略。
         */
        PRIOR("prior", true, false, false, "tasks", "entities", "files"),

        /**
         * 委派结果。一次性便签，不计入预算。
         */
        DELEGATE_RESULT("delegate_result"),

        /**
         * 输入契约。固定说明，不计入预算。
         */
        INPUT_SCHEMA("input_schema"),

        /**
         * 输出契约。固定说明，不计入预算。
         */
        OUTPUT_SCHEMA("output_schema"),

        /**
         * 工具目录。固定说明，不计入预算。
         */
        TOOL_CATALOG("tool_catalog"),

        /**
         * 能力用法。固定说明，不计入预算。
         */
        CAPABILITY_GUIDE("capability_guide"),

        /**
         * 任务内步骤。固定说明，不计入预算。
         */
        TASK_PLAN("task_plan"),

        /**
         * 节点目标。固定说明，不计入预算。
         */
        NODE_GOAL("node_goal"),

        /**
         * 当前时间。固定说明，不计入预算。
         */
        NOW("now");

        /**
         * 提示词里的标签名。
         */
        private final String code;

        /**
         * 是否计入数据预算。
         */
        private final boolean budgeted;

        /**
         * 超预算时是否从数组末尾省略（末尾为更旧的条目）。
         */
        private final boolean trimFromEnd;

        /**
         * 超预算时是否先把条目的 value 换成证据引用，再省略条目。
         */
        private final boolean refBeforeOmit;

        /**
         * 对象块上可逐条省略的数组字段，按声明顺序。
         */
        private final List<String> trimmableFields;

        /**
         * 不计入预算、也没有可裁字段的标签。
         *
         * @param code 提示词里的标签名
         */
        BlockTag(String code) {
            this(code, false, false, false);
        }

        /**
         * @param code            提示词里的标签名
         * @param budgeted        是否计入数据预算
         * @param trimFromEnd     是否从末尾省略
         * @param refBeforeOmit   是否先换引用再省略
         * @param trimmableFields 对象块上可裁的数组字段；没有时只裁根数组
         */
        BlockTag(String code, boolean budgeted, boolean trimFromEnd, boolean refBeforeOmit, String... trimmableFields) {
            this.code = code;
            this.budgeted = budgeted;
            this.trimFromEnd = trimFromEnd;
            this.refBeforeOmit = refBeforeOmit;
            this.trimmableFields = trimmableFields.length == 0 ? List.of() : Arrays.stream(trimmableFields).toList();
        }

        /**
         * @return 提示词里的标签名
         */
        public String code() {
            return code;
        }

        /**
         * @return 计入数据预算时为 {@code true}
         */
        public boolean budgeted() {
            return budgeted;
        }

        /**
         * @return 从末尾省略时为 {@code true}
         */
        public boolean trimFromEnd() {
            return trimFromEnd;
        }

        /**
         * @return 先换引用再省略时为 {@code true}
         */
        public boolean refBeforeOmit() {
            return refBeforeOmit;
        }

        /**
         * @return 可裁字段；根数组块为空列表
         */
        public List<String> trimmableFields() {
            return trimmableFields;
        }

        /**
         * 是否为任务前情块。
         *
         * @return 前情块为 {@code true}
         */
        public boolean prior() {
            return this == PRIOR;
        }
    }

    /**
     * 一块带标签的投影。
     *
     * @param tag     块标签
     * @param payload 将被 {@code JsonCodec} 序列化的 record / 列表
     */
    public record TaggedBlock(BlockTag tag, Object payload) {

        /**
         * 是否计入数据预算。
         *
         * @return 标签上声明的预算标记
         */
        public boolean budgeted() {
            return tag.budgeted();
        }
    }

    /**
     * {@code node_goal}：当前节点的标识、目标、回复语言、技能手册和平台上下文摘要。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record NodeGoalView(String nodeId, @Nullable String objective, @Nullable String userGoal,
                               String replyLanguage, @Nullable String skillManual, @Nullable ExecutionMode mode, @Nullable String target,
                               @Nullable String phaseHint, @Nullable String delegateCatalog,
                               @Nullable String profileText, @Nullable JsonNode platform) {

    }

    /**
     * {@code input_schema}：节点输入契约以及当前已经绑定的输入值。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InputSchemaView(@Nullable List<InputFieldView> declared, @Nullable List<SourcedEntry> bound) {

    }

    /**
     * 契约声明的一项 input：名称、是否必填、来源路径与当前绑定值。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InputFieldView(String name, boolean required, @Nullable String from, @Nullable String provider,
                                 @Nullable JsonNode value, @Nullable SourceType sourceType, @Nullable Boolean missing) {

    }

    /**
     * {@code output_schema}：节点输出契约以及当前已写入的输出值。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OutputSchemaView(@Nullable List<OutputFieldView> declared, @Nullable List<SourcedEntry> written) {

    }

    /**
     * 契约声明的一项 output：类型、必填性、展示限制与共享范围。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OutputFieldView(String name, OutputType type, boolean required, @Nullable List<String> fields,
                                  @Nullable Integer minItems, @Nullable String hint, @Nullable ShareScope share,
                                  @Nullable String entityType) {

    }

    /**
     * 携带来源类型和引用路径的投影值。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SourcedEntry(String name, JsonNode value, SourceType sourceType, @Nullable String ref) {

    }

    /**
     * 超长值占位：因大小限制未完整展开的值及其摘要统计。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OmittedValue(boolean omitted, int chars, @Nullable Integer items, @Nullable Integer fields) {

    }

    /**
     * {@code capability_guide} 一条：通用能力工具的用法。
     *
     * @param tool  工具名
     * @param guide 用法说明
     */
    public record CapabilityGuideView(String tool, String guide) {

    }

    /**
     * {@code upstream_evidence} 一条：上游节点查询结果按抽取项给出的原文。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UpstreamEvidenceView(String nodeId, String evidenceId, String tool, @Nullable String key, String path,
                                       JsonNode value) {

    }

    /**
     * {@code evidence_digest} 一条：工具证据摘要，不含可能较大的原始报文。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EvidenceItemView(String evidenceId, String tool, EvidenceStatus status,
                                   @Nullable Boolean businessOk, @Nullable Boolean empty,
                                   @Nullable List<ExtractCountView> extractCounts, FailureKind failureKind,
                                   @Nullable String argsBrief, @Nullable String resultBrief) {

    }

    /**
     * extracts 计数：某个提取字段在证据中的出现次数。
     */
    public record ExtractCountView(String key, int count) {

    }

    /**
     * {@code shared}：任务级和会话级共享值的只读投影。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SharedView(@Nullable List<SourcedEntry> task, @Nullable List<SourcedEntry> session) {

    }

    /**
     * {@code prior}：可供当前节点参考的任务前情、实体摘要，以及本会话出现过的图片和视频。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PriorView(@Nullable List<PriorTaskView> tasks, @Nullable List<PriorEntityView> entities,
                            @Nullable List<ConversationFileView> files) {

    }

    /**
     * 本会话出现过的一个图片或视频，按出现先后排列。
     *
     * <p>直接取自会话消息，不依赖任务记录：没有开任务的消息、较早任务里的文件也能引用。</p>
     *
     * @param fileId 文件库 ID
     * @param type   附件类型名（{@code IMAGE}、{@code VIDEO}）
     * @param name   文件名或标题
     * @param from   来源：{@code USER} 用户上传，{@code AGENT} 生成
     * @param desc   画面描述摘录；没有时不出现
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ConversationFileView(Long fileId, String type, String name, String from, @Nullable String desc) {

    }

    /**
     * 任务前情里一条历史任务的最小展示视图。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PriorTaskView(String taskId, @Nullable String goal, TaskStatus status, @Nullable String summary,
                                @Nullable String request, @Nullable RejectedView rejected,
                                @Nullable List<FileView> files) {

    }

    /**
     * 前情或检索命中里一个可引用文件的最小视图。
     *
     * @param fileId 文件库 ID
     * @param type   附件类型名（如 {@code IMAGE}、{@code VIDEO}）
     * @param name   文件名或标题
     */
    public record FileView(Long fileId, String type, String name) {

        /**
         * 只保留带 fileId 的附件，转成文件视图；没有时为 {@code null}。
         *
         * @param attachments 附件；可空
         * @return 文件视图；空则为 {@code null}
         */
        public static @Nullable List<FileView> listOf(@Nullable List<Attachment> attachments) {
            if (Collections.isEmpty(attachments)) {
                return null;
            }
            List<FileView> files = new ArrayList<>();
            for (Attachment attachment : attachments) {
                Long fileId = attachment.fileId();
                // 无 fileId 的（表格、生成中）不进视图
                if (Objects.isNull(fileId)) {
                    continue;
                }
                files.add(new FileView(fileId, attachment.type().name(), attachment.title()));
            }
            return files.isEmpty() ? null : files;
        }
    }

    /**
     * {@code task_plan}：任务内一个步骤；{@code current} 仅当前节点为 true。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PlanStepView(@Nullable String title, NodeStatus status, @Nullable Boolean current) {

    }

    /**
     * 前情任务中被用户拒绝的待批动作。
     */
    public record RejectedView(String tool, JsonNode args) {

    }

    /**
     * 任务前情里一条实体的最小展示视图。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PriorEntityView(String key, String displayName, @Nullable String taskId) {

    }

    /**
     * {@code delegate_result}：委托节点的执行结果摘要。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DelegateResultView(@Nullable String skillKey, String status, @Nullable String errorCode,
                                     @Nullable String errorMessage) {

    }

    /**
     * {@code tool_catalog} 一项：可供模型选择的工具目录项。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolItemView(String name, @Nullable Boolean builtin, @Nullable String label,
                               @Nullable Boolean confirm, @Nullable List<ArgItemView> args) {

    }

    /**
     * 工具参数路径、缺参处理提示、允许取值（契约 {@code enumValues}，未配置不输出）与是否由平台填写
     * （取值来自平台或契约常量时为 {@code true}，否则不输出）。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ArgItemView(String path, @Nullable String label, @Nullable String missingAction,
                              @Nullable String missingTool, @Nullable List<String> allowed, @Nullable Boolean injected) {

    }
}
