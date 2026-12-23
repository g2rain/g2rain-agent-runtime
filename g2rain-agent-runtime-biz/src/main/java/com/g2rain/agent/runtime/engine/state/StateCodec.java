package com.g2rain.agent.runtime.engine.state;


import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.task.EntityEntry;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.NodeSpace;
import com.g2rain.agent.runtime.domain.state.task.Prior;
import com.g2rain.agent.runtime.domain.state.task.TaskCheckpoint;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.state.task.TaskRecord;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Redis 结构与领域对象成对编解码。
 *
 * <p>每种结构的空值写法、任务 Hash 字段名和跳过字段都集中在此，供回灌与 flush 共用。</p>
 *
 * @author alpha
 * @since 2026/11/22
 */
public final class StateCodec {

    /**
     * 模型容量 Hash 中缺省选中模型名字段。
     */
    public static final String DEFAULT_SELECTED_MODEL = "_defaultSelectedModel";

    /**
     * 会话冷态 JSON 信封：共享值。
     */
    public static final String SESSION_BLOB_SHARED = "shared";

    /**
     * 会话冷态 JSON 信封：模型容量。
     */
    public static final String SESSION_BLOB_CAPACITIES = "modelCapacities";

    /**
     * 会话冷态 JSON 信封：缺省选中模型。
     */
    public static final String SESSION_BLOB_DEFAULT_MODEL = "defaultSelectedModel";

    /**
     * 任务 Hash 字段：任务元数据 JSON。
     */
    public static final String FIELD_METADATA = "metadata";

    /**
     * 任务 Hash 字段：任务图 JSON（节点与边保持原顺序）。
     */
    public static final String FIELD_GRAPH = "graph";

    /**
     * 任务 Hash 字段：断点 JSON。
     */
    public static final String FIELD_CHECKPOINT = "checkpoint";

    /**
     * 任务 Hash 字段：任务级共享值 JSON。
     */
    public static final String FIELD_SHARED = "shared";

    /**
     * 任务 Hash 字段：前情 JSON。
     */
    public static final String FIELD_PRIOR = "prior";

    /**
     * 任务 Hash 字段前缀：节点空间，后接 nodeId。
     */
    public static final String SPACE_PREFIX = "space:";

    /**
     * 任务 Hash 字段前缀：节点证据数组，后接 nodeId。
     */
    public static final String EVIDENCE_PREFIX = "evidence:";

    /**
     * 栅栏与任务元数据 Hash 中的版本字段；由 Lua 维护，对象写入时跳过。
     */
    private static final String VERSION = "version";

    /**
     * 会话栅栏的用户字段。
     */
    private static final String USER_ID = "userId";

    /**
     * 会话栅栏的活动任务字段。
     */
    private static final String ACTIVE_TASK_ID = "activeTaskId";

    /**
     * 会话栅栏的上一轮 trace 字段。
     */
    private static final String LAST_TRACE_ID = "lastTraceId";

    /**
     * 属性与嵌套 JSON 编解码。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 实体 Hash 值的反序列化类型。
     */
    private static final TypeReference<EntityEntry> ENTITY = new TypeReference<>() {

    };

    /**
     * 共享值的来源包装类型。
     */
    private static final TypeReference<Sourced<Object>> SOURCED = new TypeReference<>() {

    };

    /**
     * 任务级共享值反序列化类型。
     */
    private static final TypeReference<Map<String, Sourced<Object>>> SHARED_MAP = new TypeReference<>() {

    };

    /**
     * 节点证据数组反序列化类型。
     */
    private static final TypeReference<List<EvidenceHead>> EVIDENCE_LIST = new TypeReference<>() {

    };

    /**
     * 回复附件列表反序列化类型。
     */
    private static final TypeReference<List<Attachment>> ATTACHMENTS = new TypeReference<>() {

    };

    /**
     * 节点结论引用的表格列表反序列化类型。
     */
    private static final TypeReference<List<TableRef>> RESULT_TABLES = new TypeReference<>() {

    };

    /**
     * 会话栅栏在 state Hash 中的字段名：取自 {@link ConversationFence} record 分量，排除 {@code @JsonIgnore} 的 conversationId。
     */
    private static final Set<String> FENCE_FIELDS = fenceFields();

    /**
     * 静态编解码工具，禁止实例化。
     */
    private StateCodec() {
    }

    /**
     * 从 {@link ConversationFence} 算出栅栏自身字段名，排除带 {@link JsonIgnore} 的分量。
     *
     * @return 不可变字段名集合
     */
    private static Set<String> fenceFields() {
        Set<String> fields = new LinkedHashSet<>();
        for (RecordComponent component : ConversationFence.class.getRecordComponents()) {
            // conversationId 在 key 上，不进 Hash
            if (component.isAnnotationPresent(JsonIgnore.class)) {
                continue;
            }
            fields.add(component.getName());
        }
        return Set.copyOf(fields);
    }

    /**
     * 附件列表 → 库列 JSON；空列表返回 {@code null}（不写空数组）。
     * <p>
     * 带 {@code generationId} 的附件不写派生字段 {@code status}、{@code fileId}（热态 Redis 与
     * {@code chat_message} 共用本方法）。
     * </p>
     *
     * @param attachments 附件；可空
     * @return JSON 文本；无可写内容时为 {@code null}
     */
    public static @Nullable String attachmentsJson(@Nullable List<Attachment> attachments) {
        ArrayNode array = attachmentsArray(attachments);
        if (Objects.isNull(array)) {
            return null;
        }
        return JSON.obj2str(array);
    }

    /**
     * 附件列表 → JSON 数组；带 {@code generationId} 时省略 {@code status}、{@code fileId}。
     *
     * @param attachments 附件；可空或空
     * @return 数组节点；无可写内容时为 {@code null}
     */
    private static @Nullable ArrayNode attachmentsArray(@Nullable List<Attachment> attachments) {
        if (Objects.isNull(attachments) || attachments.isEmpty()) {
            return null;
        }
        ArrayNode array = JsonNodeFactory.instance.arrayNode();
        for (Attachment attachment : attachments) {
            ObjectNode node = array.addObject();
            // 类型必写
            node.put("type", attachment.type().name());
            node.put("title", Objects.toString(attachment.title(), ""));
            node.put("content", Objects.toString(attachment.content(), ""));
            // 有 generationId：只持久化生成记录指针，status / fileId 读出时再回填
            if (Objects.nonNull(attachment.generationId())) {
                node.put("generationId", attachment.generationId());
                continue;
            }
            if (Objects.nonNull(attachment.fileId())) {
                node.put("fileId", attachment.fileId());
            }
        }
        return array;
    }

    /**
     * 库列 JSON → 附件列表；空白或空数组返回 {@code null}。
     *
     * @param raw JSON 文本；可空
     * @return 附件列表；无可读内容时为 {@code null}
     */
    public static @Nullable List<Attachment> attachments(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }

        List<Attachment> list = JSON.str2obj(raw, ATTACHMENTS);
        if (Objects.isNull(list) || list.isEmpty()) {
            return null;
        }

        return List.copyOf(list);
    }

    /**
     * 表格引用 → 库列 JSON；空列表返回 {@code null}（不写空数组）。
     *
     * @param tables 表格引用；可空
     * @return JSON 文本；无可写内容时为 {@code null}
     */
    public static @Nullable String resultTablesJson(@Nullable List<TableRef> tables) {
        if (Objects.isNull(tables) || tables.isEmpty()) {
            return null;
        }
        return JSON.obj2str(tables);
    }

    /**
     * 库列 JSON → 表格引用；空白或空数组返回 {@code null}。
     *
     * @param raw JSON 文本；可空
     * @return 表格引用；无可读内容时为 {@code null}
     */
    public static @Nullable List<TableRef> resultTables(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }

        List<TableRef> list = JSON.str2obj(raw, RESULT_TABLES);
        if (Objects.isNull(list) || list.isEmpty()) {
            return null;
        }

        return List.copyOf(list);
    }

    /**
     * Redis {@code state} Hash → 会话栅栏；{@code conversationId} 在 key 上。
     * 只取栅栏自身字段，摘要等其它 field 不参与解析。
     *
     * @param conversationId 会话 id
     * @param hash           hGetAll 结果
     * @return 栅栏；Hash 空或缺字段时补默认值
     */
    public static ConversationFence fence(String conversationId, Map<String, String> hash) {
        Map<String, String> fenceHash = new LinkedHashMap<>();
        for (String field : FENCE_FIELDS) {
            String value = hash.get(field);
            // 缺失字段跳过，由 HashCodec / 下方默认值补齐
            if (Objects.isNull(value)) {
                continue;
            }
            fenceHash.put(field, value);
        }
        ConversationFence parsed = HashCodec.toObject(fenceHash, ConversationFence.class);
        if (Objects.isNull(parsed)) {
            return new ConversationFence(conversationId, null, null, 0L, null, System.currentTimeMillis());
        }
        long updatedAt = parsed.updatedAt() == 0L ? System.currentTimeMillis() : parsed.updatedAt();
        return new ConversationFence(conversationId, parsed.userId(), parsed.activeTaskId(), parsed.version(),
            parsed.lastTraceId(), updatedAt);
    }

    /**
     * 会话栅栏 → Hash：不含 {@code version}、不含 null 字段；{@code conversationId} 不进 Hash。
     *
     * @param fence 栅栏
     * @return field → JSON 文本
     */
    public static Map<String, String> fenceHash(ConversationFence fence) {
        return HashCodec.toHash(fence, VERSION);
    }

    /**
     * 栅栏中值为 null、flush 时应 HDEL 的字段名（不含 {@code version}）。
     *
     * @param fence 栅栏
     * @return 待删除的字段名
     */
    public static List<String> fenceCleared(ConversationFence fence) {
        List<String> fields = new ArrayList<>();
        if (Objects.isNull(fence.userId())) {
            fields.add(USER_ID);
        }
        if (Objects.isNull(fence.activeTaskId())) {
            fields.add(ACTIVE_TASK_ID);
        }
        if (Objects.isNull(fence.lastTraceId())) {
            fields.add(LAST_TRACE_ID);
        }
        return fields;
    }

    /**
     * 实体 Hash → {@code type:id →} 实体。
     *
     * @param hash Redis hGetAll
     * @return 实体索引；空 Map 表示没有实体
     */
    public static Map<String, EntityEntry> entities(Map<String, String> hash) {
        Map<String, EntityEntry> entities = new LinkedHashMap<>();
        hash.forEach((field, raw) -> {
            EntityEntry parsed = JSON.str2obj(raw, ENTITY);
            if (Objects.isNull(parsed)) {
                return;
            }

            // 字段名 type:id 只在读 Hash 时解析一次，写入实体分量
            int sep = field.indexOf(EntityEntry.KEY_SEPARATOR);
            String type = sep > 0 ? field.substring(0, sep) : field;
            String id = sep > 0 && sep < field.length() - 1 ? field.substring(sep + 1) : "";
            entities.put(field, new EntityEntry(type, id, parsed.displayName(), parsed.attrs(),
                parsed.taskId(), parsed.evidenceId(), parsed.seenAt(), parsed.mentions()));
        });
        return entities;
    }

    /**
     * 实体索引 → Hash。
     *
     * @param entities {@code type:id →} 实体
     * @return field → JSON 文本
     */
    public static Map<String, String> entitiesHash(Map<String, EntityEntry> entities) {
        Map<String, String> hash = new LinkedHashMap<>();
        entities.forEach((field, entry) -> hash.put(field, JSON.obj2str(entry)));
        return hash;
    }

    /**
     * 共享值 Hash → 带源值。
     *
     * @param hash Redis hGetAll
     * @return 带源值；空 Map 表示没有共享字段
     */
    public static Map<String, Sourced<?>> shared(Map<String, String> hash) {
        Map<String, Sourced<?>> shared = new LinkedHashMap<>();
        hash.forEach((field, raw) -> {
            Sourced<?> value = JSON.str2obj(raw, SOURCED);
            if (Objects.nonNull(value)) {
                shared.put(field, value);
            }
        });
        return shared;
    }

    /**
     * 共享值 → Hash。
     *
     * @param shared 带源值
     * @return field → JSON 文本
     */
    public static Map<String, String> sharedHash(Map<String, Sourced<?>> shared) {
        Map<String, String> hash = new LinkedHashMap<>();
        shared.forEach((field, value) -> hash.put(field, JSON.obj2str(value)));
        return hash;
    }

    /**
     * 模型容量 Hash → 映射（跳过缺省选中模型字段）。
     *
     * @param hash Redis hGetAll
     * @return 模型名 → 容量
     */
    public static Map<String, ModelCapacity> modelCapacities(Map<String, String> hash) {
        Map<String, ModelCapacity> capacities = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : hash.entrySet()) {
            String field = entry.getKey();
            if (Objects.equals(field, DEFAULT_SELECTED_MODEL)) {
                continue;
            }
            ModelCapacity capacity = JSON.str2obj(entry.getValue(), ModelCapacity.class);
            if (Objects.nonNull(capacity)) {
                capacities.put(field, capacity);
            }
        }
        return capacities;
    }

    /**
     * 模型容量 Hash → 缺省选中模型名。
     *
     * @param hash Redis hGetAll
     * @return 缺省选中模型名；没有为 {@code null}
     */
    public static @Nullable String defaultSelectedModel(Map<String, String> hash) {
        String raw = hash.get(DEFAULT_SELECTED_MODEL);
        if (Strings.isBlank(raw)) {
            return null;
        }
        return Strings.blankToNull(JSON.str2obj(raw, String.class));
    }

    /**
     * 模型容量与缺省选中模型 → Hash。
     *
     * @param capacities           模型名 → 容量
     * @param defaultSelectedModel 缺省选中模型名；可空
     * @return field → JSON 文本
     */
    public static Map<String, String> modelCapacitiesHash(Map<String, ModelCapacity> capacities,
                                                          @Nullable String defaultSelectedModel) {
        Map<String, String> hash = new LinkedHashMap<>();
        capacities.forEach((model, capacity) -> hash.put(model, JSON.obj2str(capacity)));
        if (Strings.isNotBlank(defaultSelectedModel)) {
            // 字符串必须经 JsonNode 再 obj2str，否则 JsonCodec 对 String 原样返回、不带引号
            hash.put(DEFAULT_SELECTED_MODEL, JSON.obj2str(JsonNodeFactory.instance.stringNode(defaultSelectedModel)));
        }
        return hash;
    }

    /**
     * 任务元数据 JSON → 对象。
     *
     * @param raw Hash 字段值；可空
     * @return 元数据；空白为 {@code null}
     */
    public static @Nullable TaskMetadata metadata(@Nullable String raw) {
        return Strings.isBlank(raw) ? null : JSON.str2obj(raw, TaskMetadata.class);
    }

    /**
     * 任务图 JSON → 对象；节点与边保持写入时的顺序。
     *
     * @param raw Hash 字段值；可空
     * @return 图；空白为 {@code null}
     */
    public static @Nullable TaskGraph graph(@Nullable String raw) {
        return Strings.isBlank(raw) ? null : JSON.str2obj(raw, TaskGraph.class);
    }

    /**
     * 断点原始文本 → 对象；空白即没有。
     *
     * @param raw Hash 字段值；可空
     * @return 断点；空白为 {@code null}
     */
    public static @Nullable TaskCheckpoint checkpoint(@Nullable String raw) {
        return Strings.isBlank(raw) ? null : JSON.str2obj(raw, TaskCheckpoint.class);
    }

    /**
     * 前情原始文本 → 对象；空白即没有。
     *
     * @param raw Hash 字段值；可空
     * @return 前情；空白为 {@code null}
     */
    public static @Nullable Prior prior(@Nullable String raw) {
        return Strings.isBlank(raw) ? null : JSON.str2obj(raw, Prior.class);
    }

    /**
     * 任务共享 JSON → 带源值。
     *
     * @param raw Hash 字段值；可空
     * @return 带源值；空白为空 Map
     */
    public static Map<String, Sourced<?>> taskShared(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return new LinkedHashMap<>();
        }
        Map<String, Sourced<Object>> parsed = JSON.str2obj(raw, SHARED_MAP);
        if (Objects.isNull(parsed) || parsed.isEmpty()) {
            return new LinkedHashMap<>();
        }
        return new LinkedHashMap<>(parsed);
    }

    /**
     * 节点空间 JSON → 对象（与 {@link com.g2rain.agent.runtime.engine.state.repo.GraphRepository} 同口径）。
     *
     * @param raw Hash 字段值；可空
     * @return 节点空间；空白为 {@code null}
     */
    public static @Nullable NodeSpace space(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return null;
        }
        return JSON.str2obj(raw, NodeSpace.class);
    }

    /**
     * 节点证据 JSON 数组 → 列表，保持发生顺序。
     *
     * @param raw Hash 字段值；可空
     * @return 证据列表；空白为空列表
     */
    public static List<EvidenceHead> evidence(@Nullable String raw) {
        if (Strings.isBlank(raw)) {
            return List.of();
        }
        List<EvidenceHead> parsed = JSON.str2obj(raw, EVIDENCE_LIST);
        return Objects.isNull(parsed) ? List.of() : List.copyOf(parsed);
    }

    /**
     * 把任务热状态编成一份 Hash：空值不写字段。
     *
     * @param metadata   任务元数据
     * @param graph      任务图
     * @param checkpoint 断点；可空
     * @param shared     任务共享
     * @param prior      前情；可空
     * @param spaces     nodeId → 节点空间
     * @param evidence   nodeId → 证据（发生顺序）
     * @return field → JSON 文本
     */
    public static Map<String, String> taskHash(TaskMetadata metadata, TaskGraph graph,
                                               @Nullable TaskCheckpoint checkpoint, Map<String, Sourced<?>> shared,
                                               @Nullable Prior prior, Map<String, NodeSpace> spaces,
                                               Map<String, List<EvidenceHead>> evidence) {
        Map<String, String> hash = new LinkedHashMap<>();
        // 元数据与图是热态判定的必要字段，始终写入
        hash.put(FIELD_METADATA, JSON.obj2str(metadata));
        hash.put(FIELD_GRAPH, JSON.obj2str(graph));
        if (Objects.nonNull(checkpoint)) {
            hash.put(FIELD_CHECKPOINT, JSON.obj2str(checkpoint));
        }
        if (Collections.isNotEmpty(shared)) {
            hash.put(FIELD_SHARED, JSON.obj2str(shared));
        }
        if (Objects.nonNull(prior)) {
            hash.put(FIELD_PRIOR, JSON.obj2str(prior));
        }
        spaces.forEach((nodeId, space) -> {
            // 节点空间直接编码为 JSON，与 GraphRepository 落库口径一致
            hash.put(SPACE_PREFIX + nodeId, JSON.obj2str(space));
        });
        evidence.forEach((nodeId, heads) -> {
            if (Collections.isEmpty(heads)) {
                return;
            }
            hash.put(EVIDENCE_PREFIX + nodeId, JSON.obj2str(heads));
        });
        return hash;
    }

    /**
     * Redis 对话列表（新→旧）→ 时间正序消息。
     *
     * @param raw lRange 结果
     * @return 交互历史
     */
    public static List<DialogueMessage> dialogue(List<String> raw) {
        return decodeList(raw, DialogueMessage.class);
    }

    /**
     * Redis 任务记录列表（新→旧）→ 时间正序记录。
     *
     * @param raw lRange 结果
     * @return 任务记录
     */
    public static List<TaskRecord> records(List<String> raw) {
        return decodeList(raw, TaskRecord.class);
    }

    /**
     * Redis 列表（新在前）解码为时间正序对象，跳过解析不到的元素。
     *
     * @param raw  lRange 结果，新的在前
     * @param type 元素类型
     * @param <T>  元素类型
     * @return 时间正序对象
     */
    private static <T> List<T> decodeList(List<String> raw, Class<T> type) {
        List<T> decoded = new ArrayList<>();
        // 列表头是最新一条，reversed 还原成发生顺序
        for (String item : raw.reversed()) {
            T value = JSON.str2obj(item, type);
            if (Objects.nonNull(value)) {
                decoded.add(value);
            }
        }
        return decoded;
    }

    /**
     * 对话消息 → Redis 列表元素。
     * <p>
     * 附件字段走 {@link #attachmentsArray}，与 {@code chat_message} 同口径。
     * </p>
     *
     * @param message 消息
     * @return JSON 文本
     */
    public static String message(DialogueMessage message) {
        JsonNode tree = JSON.obj2node(message);
        // 有附件时换成持久化口径的数组，去掉 generation 附件上的派生字段
        if (tree instanceof ObjectNode object) {
            ArrayNode attachments = attachmentsArray(message.getAttachments());
            if (Objects.nonNull(attachments)) {
                object.set("attachments", attachments);
            } else {
                object.remove("attachments");
            }
        }
        return JSON.obj2str(tree);
    }

    /**
     * 任务记录 → Redis 列表元素。
     *
     * @param record 记录
     * @return JSON 文本
     */
    public static String record(TaskRecord record) {
        return JSON.obj2str(record);
    }
}
