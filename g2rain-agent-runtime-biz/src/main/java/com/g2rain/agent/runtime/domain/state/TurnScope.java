package com.g2rain.agent.runtime.domain.state;


import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.domain.state.progress.TurnProgress;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.RejectedAction;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.spi.Attachment;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * TurnScope（本轮内存视图）：会话栅栏、活跃任务与尚未 flush 的改动。
 * <p>由 {@code RuntimeStateFacade.begin} 返回；写操作记在本对象上，经 flush / persist 提交。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
public interface TurnScope {

    /**
     * @return 机构 id
     */
    Long organId();

    /**
     * @return 当前用户 id
     */
    Long userId();

    /**
     * @return 本轮 traceId（与网关 requestId 对应）
     */
    String traceId();

    /**
     * 本轮用户消息 id；begin 写入用户原文时记下，纯按钮动作无用户消息时为空。
     *
     * @return 消息 id；没有为 {@code null}
     */
    @Nullable
    String userMessageId();

    /**
     * @return 本轮平台身份快照（begin 时拍定）
     */
    Platform platform();

    /**
     * 本轮时区。begin 时按请求的 {@code timeZone} 解析，缺失或不合法时用服务端缺省时区。
     *
     * @return 本轮时区
     */
    ZoneId zone();

    /**
     * 同一轮内按技能取 MCP 工具回调：已缓存则直接返回，否则调用装载函数拉一次并记下。
     * 缓存只活在本轮视图上，轮次结束即失效。
     *
     * @param skillKey 技能键
     * @param loader   未命中时的装载；只在未缓存时调用，返回的列表会被复制保存
     * @return 该技能的 MCP 回调；没有工具时为空列表
     */
    List<ToolCallback> mcpCallbacks(String skillKey, Supplier<List<ToolCallback>> loader);

    /**
     * @return 会话栅栏 Hash（version / lastTraceId / activeTaskId）
     */
    ConversationFence conversation();

    /**
     * 最近若干条不带 nodeId 的交互历史（用户消息与最终回复）。
     *
     * @param limit 最多条数
     * @return 从新到旧或按存储顺序的消息
     */
    List<DialogueMessage> dialogue(int limit);

    /**
     * 含中间文字的完整交互历史。
     *
     * @return 已加载及本轮追加的全部消息
     */
    List<DialogueMessage> allDialogue();

    /**
     * 会话滚动摘要。没有摘要时为空，调用方不要把空摘要写进提示词。
     *
     * @return 摘要
     */
    Optional<DialogueSummary> summary();

    /**
     * @return 已结束任务的回合摘要，时间正序（最新一条在末尾）
     */
    List<TaskRecord> records();

    /**
     * @return 最近结束的一条任务记录；没有为空
     */
    Optional<TaskRecord> latestRecord();

    /**
     * @return 会话记忆实体索引，field = type:id
     */
    Map<String, EntityEntry> entities();

    /**
     * @return 活跃任务元数据；无任务为空
     */
    Optional<TaskMetadata> task();

    /**
     * @return 当前任务图；无任务时为空图
     */
    TaskGraph graph();

    /**
     * @return 当前断点（仍在等待用户）；未挂起或本轮已回应为空
     */
    Optional<TaskCheckpoint> checkpoint();

    /**
     * 本轮已被用户回应、已消费的断点。
     *
     * <p>节点被唤醒时断点即被消费：之后 {@link #checkpoint()} 为空，节点续跑用本方法读取待批写操作、
     * 追问字段等现场。例：确认续跑时从这里取 {@code pendingAction} 派发写工具。</p>
     *
     * @return 本轮已回应的断点；本轮未恢复为空
     */
    Optional<TaskCheckpoint> resumed();

    /**
     * @return 任务级共享值
     */
    Map<String, Sourced<?>> shared();

    /**
     * @return 任务前情；无任务或未生成时为空
     */
    Optional<Prior> prior();

    /**
     * @return 会话级共享值（任务结束不删）
     */
    Map<String, Sourced<?>> sessionShared();

    /**
     * 追加 AGENT 消息（中间文字、最终回复、确认卡片）。
     *
     * @param message 待追加消息
     */
    void append(DialogueMessage message);

    /**
     * @return 本轮最终回复（AGENT_REPLY 且无节点）；尚未生成时为空
     */
    Optional<DialogueMessage> reply();

    /**
     * 记下本轮实际调用的模型，最终回复按最后一次调用落库。
     *
     * @param model 模型服务返回的模型名；空白忽略
     */
    void recordModel(@Nullable String model);

    /**
     * 按模型名写入容量（会话级，跨轮沿用）。
     *
     * @param modelName 模型名
     * @param capacity  容量
     */
    void putModelCapacity(String modelName, ModelCapacity capacity);

    /**
     * 按模型名读取容量。
     *
     * @param modelName 模型名
     * @return 已缓存的容量；没有为 {@code null}
     */
    @Nullable
    ModelCapacity modelCapacity(String modelName);

    /**
     * @return 会话内全部模型容量快照
     */
    Map<String, ModelCapacity> modelCapacities();

    /**
     * 记下未指定模型时 nexus 实际选中的模型名。
     *
     * @param modelName 模型名；空白忽略
     */
    void recordDefaultSelectedModel(String modelName);

    /**
     * @return 未指定模型时上次缺省选中的模型名；没有为 {@code null}
     */
    @Nullable
    String defaultSelectedModel();

    /**
     * 按模型名取会话内容量：有 {@code model} 按它查，否则按 {@link #defaultSelectedModel()} 查。
     *
     * @param model 本次请求模型名；可空
     * @return 已缓存的容量；查不到为 {@code null}
     */
    @Nullable
    ModelCapacity capacityFor(@Nullable String model);

    /**
     * @return 本轮执行过程
     */
    TurnProgress progress();

    /**
     * 为本轮最终回复追加一条附件；超过数量或字符上限时抛 {@link IllegalStateException}。
     *
     * @param attachment 附件
     */
    void attach(Attachment attachment);

    /**
     * @return 本轮已添加的附件快照
     */
    List<Attachment> attachments();

    /**
     * 用户原文拼上本轮用户消息里已有描述的图片/视频附件。
     *
     * @param userInput 用户原文；可空
     * @return 拼接后的文本；没有描述时为原文或空串
     */
    String userInputWithAttachments(@Nullable String userInput);

    /**
     * 本轮是否已降为形态 B：意图判断与 ReAct 不再带图片/视频内容块。
     *
     * @return 已降为形态 B 时为 {@code true}
     */
    boolean mediaFormB();

    /**
     * 本轮改为形态 B，之后的模型请求去掉内容块。
     */
    void markMediaFormB();

    /**
     * 本轮内已缓存的图片 data URL。
     *
     * @param fileId 文件库 ID
     * @return data URL；还没取过为 {@code null}
     */
    @Nullable String cachedImageDataUrl(Long fileId);

    /**
     * 记下本轮图片 data URL，同一文件不再向文件库取内容。
     *
     * @param fileId  文件库 ID
     * @param dataUrl data URL
     */
    void cacheImageDataUrl(Long fileId, String dataUrl);

    /**
     * 更新本轮用户消息里某附件的 content（描述），并标记对话待刷写。
     *
     * @param fileId      文件库 ID
     * @param description 画面描述
     */
    void updateUserAttachmentContent(Long fileId, String description);

    /**
     * 本轮用户消息上的图片/视频附件快照。
     *
     * @return 媒体附件；没有时为空列表
     */
    List<Attachment> turnUserMediaAttachments();

    /**
     * @return 本轮新建会话时的标题；会话已存在为空
     */
    Optional<String> createdTitle();

    /**
     * 开新任务并设置 activeTaskId。
     *
     * @param metadata 任务元数据
     * @param prior    创建时生成的前情
     * @return 写入后的元数据
     */
    @SuppressWarnings("UnusedReturnValue")
    TaskMetadata start(TaskMetadata metadata, Prior prior);

    /**
     * 写入或扩展任务图（含委派加节点与边）。
     *
     * @param graph 任务图
     */
    void plan(TaskGraph graph);

    /**
     * 设置当前焦点节点 currentNodeId。
     *
     * @param nodeId 节点 id
     */
    void focus(String nodeId);

    /**
     * 更新图中节点状态。
     *
     * @param nodeId       节点 id
     * @param status       新状态
     * @param errorCode    失败码；成功为空
     * @param errorMessage 失败说明；成功为空
     */
    void mark(String nodeId, NodeStatus status, @Nullable String errorCode, @Nullable String errorMessage);

    /**
     * 写下目标是否达成；没有活跃任务时忽略。
     *
     * @param goalMet 目标已达成时为 {@code true}
     */
    void setGoalMet(boolean goalMet);

    /**
     * 写下任务目标摘要；没有活跃任务时忽略。
     *
     * @param goalSummary 目标摘要
     */
    void setGoalSummary(String goalSummary);

    /**
     * 记下用户拒绝的待批动作；没有活跃任务时忽略。
     *
     * @param rejection 被拒绝的动作
     */
    void recordRejection(RejectedAction rejection);

    /**
     * 写下任务状态；没有活跃任务时忽略。停图时由 Halt 效果调用。
     *
     * @param status 任务状态
     */
    void setTaskStatus(TaskStatus status);

    /**
     * 挂起任务，写入断点与 suspendedAt。
     *
     * @param checkpoint 断点
     */
    void suspend(TaskCheckpoint checkpoint);

    /**
     * 消费当前断点并写恢复审计；没有当前断点时只把任务置为运行中。
     *
     * <p>同一轮重复调用只在第一次记录恢复动作，消费后的断点经 {@link #resumed()} 读取。</p>
     *
     * @param action    用户恢复动作
     * @param messageId 触发恢复的消息 id
     */
    void resume(ResumeAction action, String messageId);

    /**
     * 写任务级共享值（契约 outputs 声明 share=TASK）。
     *
     * @param key   共享键
     * @param value 带来源的值
     */
    void share(String key, Sourced<?> value);

    /**
     * 写会话级共享值（share=SESSION），任务结束不删除。
     *
     * @param key   共享键
     * @param value 带来源的值
     */
    void shareSession(String key, Sourced<?> value);

    /**
     * 标记任务结束；persist 成功后才删任务键、写 records。
     *
     * @param status       终态
     * @param finalMessage 收口文案
     */
    void close(TaskStatus status, String finalMessage);

    /**
     * 本轮中止：只把当前节点或仍在 RUNNING 的节点标 FAILED，关任务；不追加回复。
     *
     * <p>用于随后仍会经 Finalizer 收口的场景，由收口统一追加唯一一条最终回复。</p>
     *
     * @param text      失败文案，写入失败节点与任务终态
     * @param errorCode 节点错误码，写入失败节点便于排查；可空
     */
    void abort(String text, @Nullable String errorCode);

    /**
     * 本轮失败收口：{@link #abort} 后追加一条 AGENT 回复。用于不再经过 Finalizer 的场景。
     *
     * @param text      面向用户的统一文案
     * @param errorCode 节点错误码，写入失败节点便于排查；可空
     */
    void fail(String text, @Nullable String errorCode);
}
