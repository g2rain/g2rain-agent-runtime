package com.g2rain.agent.runtime.engine.state;


import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.Platform;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueSummary;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueRole;
import com.g2rain.agent.runtime.domain.state.dialogue.MessageType;
import com.g2rain.agent.runtime.domain.state.progress.TurnProgress;
import com.g2rain.agent.runtime.domain.state.task.ClosedTask;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.NodeSpace;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.RejectedAction;
import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import com.g2rain.agent.runtime.domain.state.task.ResumeMark;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.domain.state.task.TaskStatus;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 本轮内存视图：会话、任务、交互历史与节点现场都先改这里，再经 Facade flush / persist 提交。
 *
 * <p>访问器返回快照；写入只影响本对象。热态 Redis 与库表不由本类直接访问。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
public final class DefaultTurnScope implements TurnScope {

    /**
     * 机构 id。
     */
    private final Long organId;

    /**
     * 当前用户 id。
     */
    private final Long userId;

    /**
     * 当前请求的链路追踪标识，用于关联消息、事件和状态变更。
     */
    private final String traceId;

    /**
     * 本轮用户消息 id；begin 追加用户原文时记下。
     */
    private @Nullable String userMessageId;

    /**
     * 会话栅栏。
     */
    private ConversationFence fence;

    /**
     * 会话对话（含中间文字）及刷写游标。
     */
    private final DialogueLog dialogue;

    /**
     * 已结束任务记录。
     */
    private final List<TaskRecord> records;

    /**
     * 实体索引。
     */
    private final Map<String, EntityEntry> entities;

    /**
     * 活跃任务；无任务为空。
     */
    private @Nullable TaskMetadata task;

    /**
     * 任务图。
     */
    private TaskGraph graph;

    /**
     * 当前断点。
     */
    private @Nullable TaskCheckpoint checkpoint;

    /**
     * 本轮已被用户回应、已消费的断点。
     */
    private @Nullable TaskCheckpoint resumed;

    /**
     * 任务级共享值。
     */
    private final Map<String, Sourced<?>> shared;

    /**
     * 任务前情；无前情为 {@code null}。
     */
    private @Nullable Prior prior;

    /**
     * 会话级共享值。
     */
    private final Map<String, Sourced<?>> sessionShared;

    /**
     * 会话内按模型名缓存的容量（来自 nexus 响应头）。
     */
    private final Map<String, ModelCapacity> modelCapacities = new LinkedHashMap<>();

    /**
     * 未指定模型时 nexus 实际选中的模型名。
     */
    private @Nullable String defaultSelectedModel;

    /**
     * 本轮恢复审计（persist 时按所属任务写入 resume 表）；换任务时不清除。
     */
    private @Nullable ResumeMark resumeMark;

    /**
     * 被新任务顶替的旧终态，persist 时一并写入。
     */
    private final List<ClosedTask> closedTasks = new ArrayList<>();

    /**
     * 本轮打开过的节点。
     */
    private final Map<String, DefaultNodeScope> nodes = new LinkedHashMap<>();

    /**
     * 本轮写入、尚未 flush 的证据报文。
     */
    private final Map<String, JsonNode> payloads = new LinkedHashMap<>();

    /**
     * 任务记录从 MySQL 读回后，下一次 flush 先删列表再整段写回。
     */
    private boolean recordsRewrite;

    /**
     * 本轮平台身份快照；begin 前默认为空。
     */
    private Platform platform = Platform.empty();

    /**
     * 本轮时区。begin 挂上请求时区；未挂上前为服务器时区。
     */
    private ZoneId zone = ZoneId.systemDefault();

    /**
     * 本轮按技能缓存的 MCP 工具回调。轮次结束随本对象丢弃，不写入热态。
     */
    private final Map<String, List<ToolCallback>> mcpBySkill = new LinkedHashMap<>();

    /**
     * 本轮开始时间（epoch ms），用于计算最终回复耗时。
     */
    private final long startedAt = System.currentTimeMillis();

    /**
     * 本轮最终回复；追加时记录。
     */
    private @Nullable DialogueMessage reply;

    /**
     * 本轮最后一次实际调用的模型名。
     */
    private @Nullable String modelUsed;

    /**
     * 本轮入站渠道；AGENT 消息落库沿用。
     */
    private @Nullable String channel;

    /**
     * 本轮执行过程。
     */
    private final TurnProgress progress = new TurnProgress();

    /**
     * 本轮回复附件（与其他可变状态一样用普通列表；本轮单线程推进）。
     */
    private final List<Attachment> attachments = new ArrayList<>();

    /**
     * 本轮附件条数上限。
     */
    private final int attachmentMaxPerTurn;

    /**
     * 单个附件 content 字符上限。
     */
    private final int attachmentMaxChars;

    /**
     * 本轮新建会话时的标题；会话已存在为空。
     */
    private @Nullable String createdTitle;

    /**
     * 本轮已降为形态 B：意图与 ReAct 不再带图片/视频内容块。
     */
    private boolean mediaFormB;

    /**
     * 本轮图片 data URL，按文件 ID 复用，避免重复拉取内容。
     */
    private final Map<Long, String> imageDataUrlCache = new LinkedHashMap<>();

    /**
     * @param organId              机构 id
     * @param userId               用户 id
     * @param traceId              本轮 traceId
     * @param fence                会话栅栏（含本轮 version）
     * @param dialogue             已加载的交互历史
     * @param records              已加载的任务记录
     * @param entities             已加载的实体
     * @param task                 活跃任务
     * @param graph                任务图；无任务时传空图
     * @param checkpoint           断点
     * @param shared               任务共享值
     * @param prior                任务前情；可空
     * @param sessionShared        会话共享值
     * @param dialogueMax          交互历史保留条数
     * @param attachmentMaxPerTurn 本轮附件条数上限
     * @param attachmentMaxChars   单个附件 content 字符上限
     */
    public DefaultTurnScope(Long organId, Long userId, String traceId, ConversationFence fence,
                            List<DialogueMessage> dialogue, List<TaskRecord> records,
                            Map<String, EntityEntry> entities, @Nullable TaskMetadata task, TaskGraph graph,
                            @Nullable TaskCheckpoint checkpoint, Map<String, Sourced<?>> shared, @Nullable Prior prior,
                            Map<String, Sourced<?>> sessionShared, int dialogueMax, int attachmentMaxPerTurn,
                            int attachmentMaxChars) {
        this.organId = organId;
        this.userId = userId;
        this.traceId = traceId;
        this.fence = fence;
        this.dialogue = new DialogueLog(dialogue, dialogueMax);
        this.records = new ArrayList<>(records);
        this.entities = new LinkedHashMap<>(entities);
        this.task = task;
        this.graph = graph;
        this.checkpoint = checkpoint;
        this.shared = new LinkedHashMap<>(shared);
        this.prior = prior;
        this.sessionShared = new LinkedHashMap<>(sessionShared);
        this.attachmentMaxPerTurn = attachmentMaxPerTurn;
        this.attachmentMaxChars = attachmentMaxChars;
    }

    /**
     * begin 时挂上本轮平台快照。
     *
     * @param platform 本轮平台上下文；可空则写入空快照
     */
    public void attachPlatform(Platform platform) {
        this.platform = Objects.requireNonNullElseGet(platform, Platform::empty);
    }

    /**
     * begin 时挂上本轮入站渠道。
     *
     * @param channel 渠道；可空
     */
    public void attachChannel(@Nullable String channel) {
        this.channel = Strings.blankToNull(channel);
    }

    /**
     * begin 时挂上本轮时区。
     *
     * @param zone 已解析的时区
     */
    public void attachZone(ZoneId zone) {
        this.zone = zone;
    }

    /**
     * @return 本轮入站渠道；未知为 {@code null}
     */
    public @Nullable String channel() {
        return channel;
    }

    /**
     * @return 机构 id
     */
    @Override
    public Long organId() {
        return organId;
    }

    /**
     * @return 用户 id
     */
    @Override
    public Long userId() {
        return userId;
    }

    /**
     * @return 本轮链路标识
     */
    @Override
    public String traceId() {
        return traceId;
    }

    /**
     * @return 本轮用户消息 id；没有为 {@code null}
     */
    @Override
    public @Nullable String userMessageId() {
        return userMessageId;
    }

    /**
     * @return 本轮平台快照
     */
    @Override
    public Platform platform() {
        return platform;
    }

    /**
     * @return 本轮时区
     */
    @Override
    public ZoneId zone() {
        return zone;
    }

    /**
     * 同一技能本轮只装载一次。换任务不丢，后续节点继续复用。
     *
     * @param skillKey 技能键
     * @param loader   未命中时的装载
     * @return 该技能的 MCP 回调；没有工具时为空列表
     */
    @Override
    public List<ToolCallback> mcpCallbacks(String skillKey, Supplier<List<ToolCallback>> loader) {
        List<ToolCallback> cached = mcpBySkill.get(skillKey);
        // 已拉过（含空列表）直接返回，不再远程 tools/list
        if (Objects.nonNull(cached)) {
            return cached;
        }

        List<ToolCallback> loaded = List.copyOf(loader.get());
        mcpBySkill.put(skillKey, loaded);
        return loaded;
    }

    /**
     * @return 会话栅栏
     */
    @Override
    public ConversationFence conversation() {
        return fence;
    }

    /**
     * 返回用于路由和提示的对话窗口。
     *
     * <p>节点内部的 Agent 消息不进入这个窗口，避免把执行细节误当成用户与 Agent
     * 的会话内容。窗口只保留最后 {@code limit} 条可路由消息；传入负数时按空窗口处理。</p>
     *
     * @param limit 最多返回的消息数量
     * @return 不可变的对话窗口
     */
    @Override
    public List<DialogueMessage> dialogue(int limit) {
        return dialogue.window(limit);
    }

    /**
     * 含中间文字的完整对话，供 flush 落 Redis。
     *
     * @return 本轮已加载及追加的全部消息
     */
    @Override
    public List<DialogueMessage> allDialogue() {
        return dialogue.all();
    }

    /**
     * 记下会话滚动摘要。Redis 没有时由装载从库表回填。
     *
     * @param summary 摘要；没有时为 {@code null}
     */
    public void rememberSummary(@Nullable DialogueSummary summary) {
        dialogue.remember(summary);
    }

    /**
     * @return 会话滚动摘要；没有时为空
     */
    @Override
    public Optional<DialogueSummary> summary() {
        return Optional.ofNullable(dialogue.summary());
    }

    /**
     * 返回会话中的已结束任务记录。
     *
     * @return 不可变的任务记录快照
     */
    @Override
    public List<TaskRecord> records() {
        return List.copyOf(records);
    }

    /**
     * 返回最近结束的一条任务记录。
     *
     * @return 记录列表末尾一条；没有为空
     */
    @Override
    public Optional<TaskRecord> latestRecord() {
        return records.isEmpty() ? Optional.empty() : Optional.of(records.getLast());
    }

    /**
     * 返回会话实体索引的只读快照。
     *
     * @return 实体键到实体条目的映射
     */
    @Override
    public Map<String, EntityEntry> entities() {
        return Collections.orderedCopy(entities);
    }

    /**
     * persist 实体双写用的可变索引。
     *
     * @return 实体索引（可变，键为 {@code type:id}）
     */
    Map<String, EntityEntry> entityIndex() {
        return entities;
    }

    /**
     * @return 当前任务元数据；尚未建任务时为空
     */
    @Override
    public Optional<TaskMetadata> task() {
        return Objects.isNull(task) ? Optional.empty() : Optional.of(task);
    }

    /**
     * @return 当前任务图；无图时为空图
     */
    @Override
    public TaskGraph graph() {
        return graph;
    }

    /**
     * @return 当前检查点；未挂起时为空
     */
    @Override
    public Optional<TaskCheckpoint> checkpoint() {
        return Objects.isNull(checkpoint) ? Optional.empty() : Optional.of(checkpoint);
    }

    /**
     * @return 本轮已回应的断点；本轮未恢复为空
     */
    @Override
    public Optional<TaskCheckpoint> resumed() {
        return Objects.isNull(resumed) ? Optional.empty() : Optional.of(resumed);
    }

    /**
     * @return 任务级共享任务记忆的只读快照
     */
    @Override
    public Map<String, Sourced<?>> shared() {
        return Collections.orderedCopy(shared);
    }

    /**
     * @return 任务前情；没有衔接包时为空
     */
    @Override
    public Optional<Prior> prior() {
        return Objects.isNull(prior) ? Optional.empty() : Optional.of(prior);
    }

    /**
     * @return 会话级共享记忆的只读快照
     */
    @Override
    public Map<String, Sourced<?>> sessionShared() {
        return Collections.orderedCopy(sessionShared);
    }

    /**
     * 把一条消息追加到本轮内存对话，并按配置裁剪最早消息。
     *
     * <p>裁剪时同步调整 Redis 和 MySQL 的已刷写计数，避免后续增量刷写跳过仍需保留的
     * 消息。Agent 最终回复追加时写入本轮耗时并记为 {@link #reply()}。</p>
     *
     * @param message 待追加消息
     */
    @Override
    public void append(DialogueMessage message) {
        // begin 写入的本轮用户原文：记下 id，供开任务与清挂起使用
        if (message.getRole() == DialogueRole.USER && Objects.equals(message.getTraceId(), traceId)) {
            userMessageId = message.getMessageId();
        }
        if (message.getRole() == DialogueRole.AGENT
            && message.getType() == MessageType.AGENT_REPLY
            && Strings.isBlank(message.getNodeId())) {
            message.setElapsedMs(Math.toIntExact(Math.max(0, message.getCreatedAt() - startedAt)));
            if (Strings.isBlank(message.getModel())) {
                message.setModel(modelUsed);
            }
            if (!attachments.isEmpty()) {
                message.setAttachments(List.copyOf(attachments));
            }
            reply = message;
        }
        dialogue.append(message);
    }

    @Override
    public Optional<DialogueMessage> reply() {
        return Objects.isNull(reply) ? Optional.empty() : Optional.of(reply);
    }

    @Override
    public void recordModel(@Nullable String model) {
        if (Strings.isNotBlank(model)) {
            this.modelUsed = model.trim();
        }
    }

    @Override
    public void putModelCapacity(String modelName, ModelCapacity capacity) {
        modelCapacities.put(modelName, capacity);
    }

    @Override
    public @Nullable ModelCapacity modelCapacity(String modelName) {
        return modelCapacities.get(modelName);
    }

    @Override
    public Map<String, ModelCapacity> modelCapacities() {
        return Collections.orderedCopy(modelCapacities);
    }

    @Override
    public void recordDefaultSelectedModel(String modelName) {
        if (Strings.isNotBlank(modelName)) {
            this.defaultSelectedModel = modelName.trim();
        }
    }

    @Override
    public @Nullable String defaultSelectedModel() {
        return defaultSelectedModel;
    }

    @Override
    public @Nullable ModelCapacity capacityFor(@Nullable String model) {
        // 指定了模型名：按该名从会话容量缓存取
        if (Strings.isNotBlank(model)) {
            return modelCapacity(model.trim());
        }
        // 未指定：回落到缺省选中模型再查
        String defaultModel = defaultSelectedModel();
        if (Strings.isNotBlank(defaultModel)) {
            return modelCapacity(defaultModel);
        }
        // 两边都没有可查的模型名
        return null;
    }

    /**
     * 回灌会话内模型容量与缺省选中模型。
     *
     * @param capacities           模型名 → 容量
     * @param defaultSelectedModel 缺省选中模型名；可空
     */
    public void restoreModelCapacities(Map<String, ModelCapacity> capacities,
                                       @Nullable String defaultSelectedModel) {
        this.modelCapacities.clear();
        this.modelCapacities.putAll(capacities);
        this.defaultSelectedModel = Strings.blankToNull(defaultSelectedModel);
    }

    @Override
    public TurnProgress progress() {
        return progress;
    }

    @Override
    public void attach(Attachment attachment) {
        Objects.requireNonNull(attachment);
        if (attachments.size() >= attachmentMaxPerTurn) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_MAX_PER_TURN, attachmentMaxPerTurn);
        }
        String content = attachment.content();
        if (content.length() > attachmentMaxChars) {
            throw new BusinessException(RuntimeErrorCode.ATTACHMENT_MAX_CHARS, attachmentMaxChars);
        }
        attachments.add(attachment);
    }

    @Override
    public List<Attachment> attachments() {
        return List.copyOf(attachments);
    }

    /**
     * 用户原文拼上本轮用户消息里已有描述的图片/视频。
     *
     * @param userInput 用户原文；可空
     * @return 拼接后的文本
     */
    @Override
    public String userInputWithAttachments(@Nullable String userInput) {
        DialogueMessage message = currentUserMessage();
        // 还没有本轮用户消息时只返回原文
        List<Attachment> media = Objects.isNull(message) ? List.of() : message.getAttachments();
        return ReactPrompt.joinUserInput(userInput, media);
    }

    /**
     * @return 已降为形态 B 时为 {@code true}
     */
    @Override
    public boolean mediaFormB() {
        return mediaFormB;
    }

    /**
     * 本轮之后的模型请求去掉内容块。
     */
    @Override
    public void markMediaFormB() {
        this.mediaFormB = true;
    }

    /**
     * @param fileId 文件库 ID
     * @return 已缓存的 data URL；没有为 {@code null}
     */
    @Override
    public @Nullable String cachedImageDataUrl(Long fileId) {
        // 描述与形态 A 可能并发读缓存
        synchronized (imageDataUrlCache) {
            return imageDataUrlCache.get(fileId);
        }
    }

    /**
     * @param fileId  文件库 ID
     * @param dataUrl data URL
     */
    @Override
    public void cacheImageDataUrl(Long fileId, String dataUrl) {
        if (Strings.isBlank(dataUrl)) {
            return;
        }
        synchronized (imageDataUrlCache) {
            imageDataUrlCache.put(fileId, dataUrl);
        }
    }

    /**
     * 替换本轮用户消息里匹配文件的描述，并让下一次 flush 重写对话列表。
     *
     * @param fileId      文件库 ID
     * @param description 画面描述
     */
    @Override
    public void updateUserAttachmentContent(Long fileId, String description) {
        DialogueMessage message = currentUserMessage();
        if (Objects.isNull(message) || Collections.isEmpty(message.getAttachments())) {
            return;
        }
        String nextContent = Objects.toString(description, "");
        List<Attachment> next = new ArrayList<>(message.getAttachments().size());
        boolean changed = false;
        for (Attachment attachment : message.getAttachments()) {
            // 同一文件的描述换成新文本，其余原样留下，顺序不变
            if (Objects.equals(attachment.fileId(), fileId)) {
                next.add(new Attachment(attachment.type(), attachment.title(), nextContent, attachment.fileId(),
                    attachment.generationId(), attachment.status()));
                changed = true;
            } else {
                next.add(attachment);
            }
        }
        if (!changed) {
            return;
        }
        message.setAttachments(List.copyOf(next));
        // 用户消息在 begin 时已经刷过，描述写回后要整段重刷
        dialogue.markRewritten();
    }

    /**
     * @return 本轮用户消息上的图片/视频
     */
    @Override
    public List<Attachment> turnUserMediaAttachments() {
        DialogueMessage message = currentUserMessage();
        if (Objects.isNull(message) || Collections.isEmpty(message.getAttachments())) {
            return List.of();
        }
        List<Attachment> media = new ArrayList<>();
        for (Attachment attachment : message.getAttachments()) {
            if (attachment.type() == AttachmentType.IMAGE || attachment.type() == AttachmentType.VIDEO) {
                media.add(attachment);
            }
        }
        return List.copyOf(media);
    }

    /**
     * 本轮用户原文那条消息。
     *
     * @return 用户消息；还没登记为 {@code null}
     */
    private @Nullable DialogueMessage currentUserMessage() {
        if (Strings.isBlank(userMessageId)) {
            return null;
        }
        for (DialogueMessage message : dialogue.all()) {
            if (Objects.equals(message.getMessageId(), userMessageId)) {
                return message;
            }
        }
        return null;
    }

    /**
     * 对话列表是否要整段重写（附件描述写回已刷过的消息，或从 MySQL 读回）。
     *
     * @return 需要先删再推入时为 {@code true}
     */
    boolean dialogueRewrite() {
        return dialogue.rewrite();
    }

    /**
     * 从 MySQL 读回对话后，让下一次 flush 整段写回 Redis。
     */
    public void markDialogueRewritten() {
        dialogue.markRewritten();
    }

    /**
     * 任务记录列表是否要整段重写（从 MySQL 读回）。
     *
     * @return 需要先删再推入时为 {@code true}
     */
    boolean recordsRewrite() {
        return recordsRewrite;
    }

    /**
     * 从 MySQL 读回任务记录后，让下一次 flush 整段写回 Redis。
     */
    public void markRecordsRewritten() {
        this.recordsRewrite = true;
    }

    /**
     * Redis flush 成功后清除任务记录整段重写标记。
     */
    public void markRecordsFlushed() {
        this.recordsRewrite = false;
    }

    @Override
    public Optional<String> createdTitle() {
        return Objects.isNull(createdTitle) ? Optional.empty() : Optional.of(createdTitle);
    }

    /**
     * 回灌时记下本轮新建会话的标题。
     *
     * @param title 新建会话的标题；会话已存在为空
     */
    public void markCreated(@Nullable String title) {
        this.createdTitle = title;
    }

    /**
     * 开始一个新任务并关闭当前活跃任务在本轮内的冷数据快照。
     *
     * <p>新任务会重置任务图、断点、任务共享值和节点现场，但保留会话级对话、实体和
     * 会话共享值；栅栏中的 activeTaskId 同步切换到新任务。</p>
     *
     * @param metadata 新任务元数据
     * @param prior    新任务使用的前情快照
     * @return 已设置为当前任务的元数据
     */
    @Override
    public TaskMetadata start(TaskMetadata metadata, Prior prior) {
        TaskMetadata closing = this.task;
        if (Objects.nonNull(closing)) {
            Map<String, NodeSpace> spaces = new LinkedHashMap<>();
            nodes.forEach((id, node) -> spaces.put(id, node.space()));
            Map<String, Sourced<?>> sharedSnapshot = new LinkedHashMap<>(this.shared);
            closedTasks.add(new ClosedTask(closing, this.graph, sharedSnapshot, this.prior,
                evidencePayloadIds(), spaces));
        }
        this.task = metadata;
        this.prior = prior;
        this.graph = new TaskGraph();
        this.checkpoint = null;
        this.resumed = null;
        this.shared.clear();
        nodes.clear();
        payloads.clear();
        // 开新任务：栅栏记下 activeTaskId
        fence = fence.withActiveTask(metadata.getTaskId());
        return metadata;
    }

    /**
     * 替换当前任务图。
     *
     * @param graph 规划得到的任务图
     */
    @Override
    public void plan(TaskGraph graph) {
        this.graph = graph;
    }

    /**
     * 设置任务当前聚焦的节点。
     *
     * @param nodeId 节点 id；没有活跃任务时忽略
     */
    @Override
    public void focus(String nodeId) {
        if (Objects.nonNull(task)) {
            task.setCurrentNodeId(nodeId);
        }
    }

    /**
     * 更新任务图中指定节点的状态和错误信息，并记下首次运行与进入终态的时间。
     *
     * @param nodeId       节点 id
     * @param status       新状态
     * @param errorCode    错误码；成功或清除错误时可为空
     * @param errorMessage 错误说明；没有错误时可为空
     */
    @Override
    public void mark(String nodeId, NodeStatus status, @Nullable String errorCode, @Nullable String errorMessage) {
        TaskNode node = graph.find(nodeId);
        if (Objects.isNull(node)) {
            return;
        }
        node.setStatus(status);
        node.setErrorCode(errorCode);
        node.setErrorMessage(errorMessage);
        long now = System.currentTimeMillis();
        if (status == NodeStatus.RUNNING && Objects.isNull(node.getStartedAt())) {
            node.setStartedAt(now);
        }
        if (status.isTerminal()) {
            node.setFinishedAt(now);
        }
    }

    /**
     * 写下目标是否达成；没有活跃任务时忽略。
     *
     * @param goalMet 目标已达成时为 {@code true}
     */
    @Override
    public void setGoalMet(boolean goalMet) {
        if (Objects.nonNull(task)) {
            task.setGoalMet(goalMet);
        }
    }

    /**
     * 写下任务目标摘要；没有活跃任务时忽略。
     *
     * @param goalSummary 目标摘要
     */
    @Override
    public void setGoalSummary(String goalSummary) {
        if (Objects.nonNull(task)) {
            task.setGoalSummary(goalSummary);
        }
    }

    /**
     * 记下用户拒绝的待批动作；没有活跃任务时忽略。
     *
     * @param rejection 被拒绝的动作
     */
    @Override
    public void recordRejection(RejectedAction rejection) {
        if (Objects.nonNull(task)) {
            task.setRejected(rejection);
        }
    }

    /**
     * 写下任务状态；没有活跃任务时忽略。
     *
     * @param status 任务状态
     */
    @Override
    public void setTaskStatus(TaskStatus status) {
        if (Objects.nonNull(task)) {
            task.setStatus(status);
        }
    }

    /**
     * 写入当前断点并将活跃任务标记为挂起。
     *
     * @param checkpoint 等待用户输入、确认或恢复处理所需的断点
     */
    @Override
    public void suspend(TaskCheckpoint checkpoint) {
        this.checkpoint = checkpoint;
        if (Objects.nonNull(task)) {
            task.setStatus(TaskStatus.SUSPENDED);
            task.setSuspendedAt(System.currentTimeMillis());
        }
    }

    /**
     * 消费当前断点并记录恢复审计信息；没有当前断点时只把任务置为运行中。
     *
     * @param action    用户选择的恢复动作
     * @param messageId 触发恢复的消息 id
     */
    @Override
    public void resume(ResumeAction action, String messageId) {
        if (Objects.nonNull(checkpoint)) {
            this.resumed = checkpoint;
            this.checkpoint = null;
            if (Objects.nonNull(task) && Strings.isNotBlank(task.getTaskId())) {
                this.resumeMark = new ResumeMark(task.getTaskId(), action, messageId, System.currentTimeMillis());
            }
        }
        if (Objects.nonNull(task)) {
            task.setStatus(TaskStatus.RUNNING);
        }
    }

    /**
     * persist 写恢复审计用。
     *
     * @return 本轮恢复标记；未恢复为空
     */
    public Optional<ResumeMark> resumeMark() {
        return Objects.isNull(resumeMark) ? Optional.empty() : Optional.of(resumeMark);
    }

    /**
     * 写入任务级共享值。
     *
     * @param key   任务内共享键
     * @param value 带来源信息的共享值
     */
    @Override
    public void share(String key, Sourced<?> value) {
        shared.put(key, value);
    }

    /**
     * 写入会话级共享值。
     *
     * @param key   跨任务共享键
     * @param value 带来源信息的共享值
     */
    @Override
    public void shareSession(String key, Sourced<?> value) {
        sessionShared.put(key, value);
    }

    /**
     * 把活跃任务标为终态并记下最终文案；会话栅栏的 activeTaskId 等到 persist 成功后再清。
     *
     * @param status       任务终态
     * @param finalMessage 回给用户的收口文案
     */
    @Override
    public void close(TaskStatus status, String finalMessage) {
        if (Objects.isNull(task)) {
            return;
        }
        task.setStatus(status);
        task.setFinalMessage(finalMessage);
        if (TaskStatus.isTerminal(status)) {
            settleOpenNodes();
        }
        // persist 成功后再清 activeTaskId；本轮先记下终态
    }

    /**
     * 任务终态时收尾未终态节点：从未开始的记 SKIPPED，已开始未结束的记 CANCELLED。
     */
    private void settleOpenNodes() {
        graph.getNodes().forEach(node -> {
            NodeStatus status = node.getStatus();
            if (status.isTerminal()) {
                return;
            }
            NodeStatus settled = status == NodeStatus.PENDING || status == NodeStatus.READY
                ? NodeStatus.SKIPPED : NodeStatus.CANCELLED;
            mark(node.getNodeId(), settled, node.getErrorCode(), node.getErrorMessage());
        });
    }

    /**
     * 本轮中止：当前节点与仍 RUNNING 的节点标 FAILED，任务 close 为 FAILED；不追加回复。
     *
     * @param text      失败文案
     * @param errorCode 稳定错误码；可空
     */
    @Override
    public void abort(String text, @Nullable String errorCode) {
        String currentId = Objects.nonNull(task) ? task.getCurrentNodeId() : null;
        if (Strings.isNotBlank(currentId)) {
            mark(currentId, NodeStatus.FAILED, errorCode, text);
        }
        graph.getNodes().forEach(node -> {
            if (node.getStatus() == NodeStatus.RUNNING
                && !Objects.equals(node.getNodeId(), currentId)) {
                mark(node.getNodeId(), NodeStatus.FAILED, errorCode, text);
            }
        });
        close(TaskStatus.FAILED, text);
    }

    /**
     * 本轮失败：{@link #abort} 后追加一条 AGENT 回复。
     *
     * @param text      失败文案
     * @param errorCode 稳定错误码；可空
     */
    @Override
    public void fail(String text, @Nullable String errorCode) {
        abort(text, errorCode);
        if (Strings.isBlank(text)) {
            return;
        }
        DialogueMessage agent = DialogueMessage.agentReply(text, traceId);
        agent.setTaskId(Objects.nonNull(task) ? task.getTaskId() : null);
        append(agent);
    }

    /**
     * persist 成功后清空 activeTaskId。
     */
    public void clearActiveTask() {
        fence = fence.withActiveTask(null);
        this.task = null;
    }

    /**
     * 用 renew 后的栅栏替换内存中的 version / lastTraceId。
     *
     * @param fence 新栅栏
     */
    public void replaceFence(ConversationFence fence) {
        this.fence = fence;
    }

    /**
     * 正常收尾：清空 lastTraceId。
     */
    public void clearLastTrace() {
        fence = fence.withoutLastTrace();
    }

    /**
     * 登记本轮打开的节点，供 flush 写 space / evidence。
     *
     * @param node 节点视图
     */
    public void attach(DefaultNodeScope node) {
        nodes.put(node.nodeId(), node);
    }

    /**
     * 按节点 id 取节点视图：已有则返回，没有则新建空节点并挂上。
     *
     * @param nodeId 节点 id
     * @return 节点视图
     */
    public DefaultNodeScope nodeOrCreate(String nodeId) {
        DefaultNodeScope existing = nodes.get(nodeId);
        // 本轮已挂上的节点直接复用
        if (Objects.nonNull(existing)) {
            return existing;
        }
        DefaultNodeScope created = new DefaultNodeScope(this, nodeId, Map.of(), Map.of(), Map.of(), List.of(), List.of(),
            0, 0);
        attach(created);
        return created;
    }

    /**
     * @return 本轮打开过的节点
     */
    public Map<String, DefaultNodeScope> nodes() {
        return nodes;
    }

    /**
     * 记下证据报文，与 EvidenceHead 同一次 flush。
     *
     * @param evidenceId 证据 id
     * @param payload    报文；空则不写
     */
    public void putPayload(String evidenceId, @Nullable JsonNode payload) {
        if (Objects.nonNull(payload) && !payload.isNull()) {
            payloads.put(evidenceId, payload);
        }
    }

    /**
     * @return 本轮证据报文
     */
    public Map<String, JsonNode> payloads() {
        return payloads;
    }

    /**
     * 当前任务全部节点证据对应的报文 id。
     *
     * @return 报文 id 列表
     */
    public List<String> evidencePayloadIds() {
        Set<String> ids = new LinkedHashSet<>();
        nodes.values().forEach(node -> node.evidence().forEach(head -> {
            if (Strings.isNotBlank(head.evidenceId())) {
                ids.add(head.evidenceId());
            }
        }));
        return List.copyOf(ids);
    }

    /**
     * Redis flush 成功后清空本轮待写报文。
     */
    public void markPayloadsFlushed() {
        payloads.clear();
    }

    /**
     * 尚未 LPUSH 的对话，包括入口登记的用户消息和本轮追加的 Agent 消息。
     *
     * @return 待写入 Redis List 的消息
     */
    public List<DialogueMessage> pendingDialogue() {
        return dialogue.pendingFlush();
    }

    /**
     * 尚未写入 MySQL 的对话（Redis flush 后仍保留，直到 persist 成功）。
     *
     * @return 待 insert 的消息
     */
    public List<DialogueMessage> pendingPersistDialogue() {
        return dialogue.pendingPersist();
    }

    /**
     * Redis flush 成功后推进已写入游标。
     */
    public void markDialogueFlushed() {
        dialogue.markFlushed();
    }

    /**
     * MySQL persist 成功后推进已落库游标。
     */
    public void markDialoguePersisted() {
        dialogue.markPersisted();
    }

    /**
     * 本轮被新任务顶替的旧终态。
     *
     * @return 快照列表
     */
    public List<ClosedTask> closedTasks() {
        return List.copyOf(closedTasks);
    }

    /**
     * 按节点取已打开视图；未打开为空。
     *
     * @param nodeId 节点 id
     * @return 节点视图
     */
    public Optional<DefaultNodeScope> node(String nodeId) {
        return Optional.ofNullable(nodes.get(nodeId));
    }
}
