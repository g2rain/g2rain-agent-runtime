package com.g2rain.agent.runtime.engine.tools.guard;


import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.spec.ExtractSpec;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.spec.ToolSpec;
import com.g2rain.agent.runtime.spec.ValueRef;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.domain.state.task.EntitySeed;
import com.g2rain.agent.runtime.domain.state.task.EvidenceHead;
import com.g2rain.agent.runtime.domain.state.task.EvidenceStatus;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.spi.Call;
import com.g2rain.agent.runtime.spi.CapabilitySpec;
import com.g2rain.agent.runtime.spi.Fact;
import com.g2rain.agent.runtime.support.tool.CapabilityCatalog;
import com.g2rain.agent.runtime.support.tool.ExternalContent;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 按 extract 的 key 与 path 精确取证。
 *
 * <p>报文按需加载；可读本节点与全部上游节点（沿依赖边追溯，含委派）的成功证据，不扫描整图。</p>
 *
 * @author alpha
 * @since 2026/10/4
 */
@Component
public class EvidenceReader {

    /**
     * JSON 编解码。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 能力工具证据的报文路径：整份报文作为一项，路径为根。
     */
    private static final String ROOT_PATH = "";

    /**
     * 运行时状态门面：读节点证据与载荷。
     */
    private final RuntimeStateFacade stateFacade;

    /**
     * 能力说明目录：识别能力工具证据，判断是否外部内容。
     */
    private final CapabilityCatalog capabilityCatalog;

    /**
     * 创建证据读取器。
     *
     * @param stateFacade       任务记忆读写门面，用于按需加载证据报文
     * @param capabilityCatalog 能力说明目录
     */
    public EvidenceReader(RuntimeStateFacade stateFacade, CapabilityCatalog capabilityCatalog) {
        this.stateFacade = stateFacade;
        this.capabilityCatalog = capabilityCatalog;
    }

    /**
     * 按已解析的 {@link ValueRef} 从成功证据中取值。
     *
     * <p>袋必须为 EVIDENCE。path 第一段是 extract key，其后为相对路径。
     * 只读本节点与全部上游节点的成功证据：本节点优先，上游由近到远，同一节点内新的在前。</p>
     *
     * @param ctx 当前工具执行上下文
     * @param ref 证据取值引用
     * @return 命中值与 EVIDENCE 来源；取不到为空
     */
    public Optional<Hit> resolve(ToolExecutionContext ctx, ValueRef ref) {
        if (ref.bag() != ValueRef.Bag.EVIDENCE || Strings.isBlank(ref.path())) {
            return Optional.empty();
        }

        // path 拆成 extract 键与其后的相对路径
        String rest = ref.path();
        int dot = rest.indexOf('.');
        String key = dot < 0 ? rest : rest.substring(0, dot);
        String rel = dot < 0 ? "" : rest.substring(dot + 1);
        if (Strings.isBlank(key)) {
            return Optional.empty();
        }

        // 按可见顺序找第一条声明了该 extract 且取得到值的证据
        for (OwnedEvidence owned : successfulEvidenceNewestFirst(ctx)) {
            ExtractSpec extract = extractOf(ctx, owned, key);
            if (Objects.isNull(extract) || Strings.isBlank(extract.getPath())) {
                continue;
            }

            EvidenceHead head = owned.head();
            JsonNode payload = stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), head.evidenceId());
            if (payload.isNull() || payload.isMissingNode()) {
                continue;
            }

            JsonNode subtree = JSON.lookupNode(payload, extract.getPath().trim());
            if (!JSON.hasValue(subtree)) {
                continue;
            }

            JsonNode value = Strings.isBlank(rel) ? subtree : JSON.lookupNode(subtree, rel);
            if (!JSON.hasValue(value)) {
                continue;
            }

            String fullPath = Strings.isBlank(rel) ? extract.getPath().trim() : extract.getPath().trim() + "." + rel;
            return Optional.of(new Hit(value, new Source(SourceType.EVIDENCE, head.evidenceId(), fullPath)));
        }

        return Optional.empty();
    }

    /**
     * 参数值是否与某条成功证据在 extract 路径上精确相等。
     *
     * @param ctx    当前工具执行上下文
     * @param argVal 待比对的入参值
     * @return 能找到相等节点为 {@code true}
     */
    public boolean matchesExact(ToolExecutionContext ctx, JsonNode argVal) {
        return findMatchingEvidenceSource(ctx, argVal).isPresent();
    }

    /**
     * 参数值是否等于某条成功证据中指定类型实体的标识。
     *
     * <p>先按证据头上已抽出的实体比对；没有时再看报文中指向该类型的关联字段，
     * 如查到的文章带有所属分类的标识，可据此查询该分类。</p>
     *
     * @param ctx    当前工具执行上下文
     * @param type   实体类型
     * @param argVal 待比对的入参值
     * @return 存在类型与标识都一致的实体或关联字段
     */
    public boolean matchesEntityId(ToolExecutionContext ctx, String type, JsonNode argVal) {
        if (!JSON.hasValue(argVal) || !argVal.isValueNode()) {
            return false;
        }

        String id = argVal.asString().trim();
        List<OwnedEvidence> evidence = successfulEvidenceNewestFirst(ctx);
        for (OwnedEvidence owned : evidence) {
            List<EntitySeed> seeds = owned.head().entities();
            if (seeds.stream().anyMatch(seed -> type.equals(seed.type()) && id.equals(seed.id()))) {
                return true;
            }
        }

        return evidence.stream().anyMatch(owned -> refersTo(ctx, owned, type, id));
    }

    /**
     * 证据的关联字段中是否有指向该类型且值等于标识的；工具没有这类字段时不读报文。
     *
     * @param ctx   当前工具执行上下文
     * @param owned 带所属节点的证据
     * @param type  实体类型
     * @param id    对象标识
     * @return 存在匹配的关联字段
     */
    private boolean refersTo(ToolExecutionContext ctx, OwnedEvidence owned, String type, String id) {
        ToolSpec tool = toolOf(ctx, owned.ownerNodeId(), owned.head().toolName());
        if (Objects.isNull(tool)) {
            return false;
        }

        for (ExtractSpec extract : tool.getExtracts()) {
            List<String> fields = extract.getRefs().entrySet().stream()
                .filter(ref -> type.equals(ref.getValue()))
                .map(Map.Entry::getKey)
                .toList();
            if (fields.isEmpty() || Strings.isBlank(extract.getPath())) {
                continue;
            }

            JsonNode payload = stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), owned.head().evidenceId());
            JsonNode records = JSON.lookupNode(payload, extract.getPath().trim());
            if (hasFieldValue(records, fields, id)) {
                return true;
            }
        }

        return false;
    }

    /**
     * 记录的指定字段中是否有等于期望值的。
     *
     * @param records 一条记录或记录数组；可空
     * @param fields  字段名
     * @param id      期望值
     * @return 存在相等的字段值
     */
    private static boolean hasFieldValue(@Nullable JsonNode records, List<String> fields, String id) {
        if (!JSON.hasValue(records)) {
            return false;
        }

        List<JsonNode> items = new ArrayList<>();
        if (records.isArray()) {
            records.forEach(items::add);
        } else {
            items.add(records);
        }

        for (JsonNode item : items) {
            for (String field : fields) {
                JsonNode value = item.path(field);
                if (value.isValueNode() && id.equals(value.asString().trim())) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * 在成功证据的 extract 子树中找与 argVal 精确相等的节点，返回 EVIDENCE 来源。
     *
     * <p>无 extracts 不认（不扫整报文）；有 extracts 时只在 {@code path} 子树内迭代遍历（显式栈，非递归）。</p>
     *
     * @param ctx    当前工具执行上下文
     * @param argVal 待比对的入参值
     * @return 相等节点对应的证据来源；找不到为空
     */
    public Optional<Source> findMatchingEvidenceSource(ToolExecutionContext ctx, JsonNode argVal) {
        if (!JSON.hasValue(argVal)) {
            return Optional.empty();
        }

        // 只看声明了 extracts 的工具证据，在每个 extract 子树里找相等节点
        for (OwnedEvidence owned : successfulEvidenceNewestFirst(ctx)) {
            ToolSpec tool = toolOf(ctx, owned.ownerNodeId(), owned.head().toolName());
            if (Objects.isNull(tool) || Collections.isEmpty(tool.getExtracts())) {
                continue;
            }

            EvidenceHead head = owned.head();
            JsonNode payload = stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), head.evidenceId());
            if (payload.isNull() || payload.isMissingNode()) {
                continue;
            }

            for (ExtractSpec extract : tool.getExtracts()) {
                if (Strings.isBlank(extract.getPath())) {
                    continue;
                }

                String base = extract.getPath().trim();
                JsonNode subtree = JSON.lookupNode(payload, base);
                if (!JSON.hasValue(subtree)) {
                    continue;
                }

                Optional<String> rel = findEqualPathIterative(subtree, argVal);
                if (rel.isPresent()) {
                    return Optional.of(new Source(SourceType.EVIDENCE, head.evidenceId(), joinExtractPath(base, rel.get())));
                }
            }
        }

        return Optional.empty();
    }

    /**
     * 在子树内按 {@link JsonCodec#nodesEqual} 找首个相等节点的相对路径；显式栈迭代，避免递归爆栈。
     *
     * @param root   搜索根
     * @param target 期望值
     * @return 相对路径；没有相等节点为空
     */
    private static Optional<String> findEqualPathIterative(JsonNode root, JsonNode target) {
        AtomicReference<@Nullable String> hit = new AtomicReference<>();
        JSON.walk(root, JsonCodec.Order.DEPTH_FIRST, (path, node, _) -> {
            if (JSON.nodesEqual(node, target)) {
                hit.set(path);
                return JsonCodec.Visit.STOP;
            }
            return JsonCodec.Visit.CONTINUE;
        });
        return Optional.ofNullable(hit.get());
    }

    /**
     * 拼接抽取基路径与相对路径。
     *
     * @param base 基路径
     * @param rel  相对路径
     * @return 完整路径
     */
    private static String joinExtractPath(String base, String rel) {
        if (Strings.isBlank(rel)) {
            return base;
        }
        return rel.charAt(0) == '[' ? base + rel : JsonCodec.child(base, rel);
    }

    /**
     * evidenceId 是否在本节点或任一上游节点的证据中（不论状态）。
     *
     * @param ctx        当前工具执行上下文
     * @param evidenceId 证据标识
     * @return 可达为 {@code true}
     */
    public boolean reachable(ToolExecutionContext ctx, String evidenceId) {
        return Strings.isNotBlank(evidenceId) && Objects.nonNull(headOf(ctx, evidenceId));
    }

    /**
     * 按 evidenceId + path 取值并与期望值相等。
     *
     * <p>只认本节点与上游节点的成功证据；不在范围内不读报文。</p>
     *
     * @param ctx        当前工具执行上下文
     * @param evidenceId 证据标识
     * @param path       报文体路径；空白表示整份报文
     * @param expected   期望值
     * @return 路径上有值且与期望精确相等
     */
    public boolean matches(ToolExecutionContext ctx, String evidenceId, @Nullable String path, JsonNode expected) {
        if (Strings.isBlank(evidenceId) || !JSON.hasValue(expected)) {
            return false;
        }
        boolean allowed = successfulEvidenceNewestFirst(ctx).stream()
            .anyMatch(owned -> Objects.equals(owned.head().evidenceId(), evidenceId));
        if (!allowed) {
            return false;
        }

        JsonNode payload = stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), evidenceId);
        if (payload.isNull() || payload.isMissingNode()) {
            return false;
        }

        JsonNode actual = Strings.isBlank(path) ? payload : JSON.lookupNode(payload, path.trim());
        return JSON.hasValue(actual) && JSON.nodesEqual(actual, expected);
    }

    /**
     * 本节点与全部上游节点（沿依赖边追溯，含委派）上「算成功」的证据。
     *
     * <p>本节点在前，上游按距离由近到远；同一节点内新的在前。带所属节点 id，便于取对应 Skill 的 extracts。</p>
     *
     * @param ctx 当前工具执行上下文
     * @return 成功证据列表；可为空列表
     */
    public List<OwnedEvidence> successfulEvidenceNewestFirst(ToolExecutionContext ctx) {
        List<OwnedEvidence> heads = new ArrayList<>();
        String nodeId = ctx.getNodeId();
        addNewestFirst(heads, nodeId, ctx.scope().evidence());
        for (String owner : ctx.getGraph().upstream(nodeId)) {
            addNewestFirst(heads, owner, stateFacade.evidenceOf(ctx.getFrame().turn(), owner));
        }

        return heads;
    }

    /**
     * 本节点及上游已成功的工具调用，含读与写。
     *
     * <p>本节点在前，上游按距离由近到远；同一节点内新的在前。条件为 {@code status == SUCCESS}、
     * {@code businessOk} 不为 {@code false}，不论结果是否为空。入参取 {@code tool_call_record.request}
     * 完整 JSON；查不到或不是对象时为空对象。事实为该调用按所属技能契约的抽取项取出的原文。</p>
     *
     * @param ctx 当前工具执行上下文
     * @return 已成功调用；没有为空列表
     */
    public List<Call> nodeCalls(ToolExecutionContext ctx) {
        List<OwnedEvidence> ownedList = successfulEvidenceNewestFirst(ctx);
        List<String> evidenceIds = new ArrayList<>();
        for (OwnedEvidence owned : ownedList) {
            evidenceIds.add(owned.head().evidenceId());
        }
        Map<String, JsonNode> argsById = stateFacade.argsOf(ctx.getFrame().turn(), evidenceIds);
        List<Call> calls = new ArrayList<>();
        for (OwnedEvidence owned : ownedList) {
            EvidenceHead head = owned.head();
            List<Fact> facts = extractsOf(ctx, owned).stream()
                .map(extract -> new Fact(extract.key(), extract.value()))
                .toList();
            calls.add(new Call(head.toolName(), callArgs(head.evidenceId(), argsById), head.sideEffect(), facts));
        }

        return calls;
    }

    /**
     * 取完整入参；缺失或非对象时记 Trace 并返回空对象。
     *
     * @param evidenceId 证据 id
     * @param argsById   批量查回的入参
     * @return JSON 对象
     */
    private static ObjectNode callArgs(String evidenceId, Map<String, JsonNode> argsById) {
        JsonNode args = argsById.get(evidenceId);
        if (args instanceof ObjectNode object) {
            return object;
        }
        Trace.at(TraceStage.TOOL, "call_args_missing").kv("evidenceId", evidenceId).warn();
        return JsonNodeFactory.instance.objectNode();
    }

    /**
     * 上游节点成功证据按抽取项取出的原文，供下游节点直接使用。
     *
     * <p>上游按距离由近到远；业务工具按契约 extracts 每个抽取项一条，能力工具整份报文一条。不含本节点。</p>
     *
     * @param ctx 当前工具执行上下文
     * @return 上游抽取原文；没有为空列表
     */
    public List<EvidenceExtract> upstreamExtracts(ToolExecutionContext ctx) {
        List<EvidenceExtract> extracts = new ArrayList<>();
        for (String owner : ctx.getGraph().upstream(ctx.getNodeId())) {
            appendExtracts(extracts, ctx, owner, stateFacade.evidenceOf(ctx.getFrame().turn(), owner));
        }

        return extracts;
    }

    /**
     * 把某节点成功证据的抽取项追加到列表。
     *
     * @param extracts 输出列表
     * @param ctx      执行上下文
     * @param owner    证据所属节点
     * @param evidence 该节点全部证据（按发生顺序）
     */
    private void appendExtracts(List<EvidenceExtract> extracts, ToolExecutionContext ctx, String owner,
                                List<EvidenceHead> evidence) {
        List<OwnedEvidence> heads = new ArrayList<>();
        addNewestFirst(heads, owner, evidence);
        for (OwnedEvidence owned : heads) {
            extracts.addAll(extractsOf(ctx, owned));
        }
    }

    /**
     * 一条成功证据按所属技能契约的抽取项取出的原文。
     *
     * @param ctx   执行上下文
     * @param owned 带所属节点的证据
     * @return 抽取原文；工具无抽取项或路径无值时为空列表
     */
    private List<EvidenceExtract> extractsOf(ToolExecutionContext ctx, OwnedEvidence owned) {
        ToolSpec tool = toolOf(ctx, owned.ownerNodeId(), owned.head().toolName());
        if (Objects.isNull(tool) || Collections.isEmpty(tool.getExtracts())) {
            return capabilityExtracts(ctx, owned);
        }

        List<EvidenceExtract> extracts = new ArrayList<>();
        JsonNode payload = stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), owned.head().evidenceId());
        for (ExtractSpec extract : tool.getExtracts()) {
            if (Strings.isBlank(extract.getPath())) {
                continue;
            }

            JsonNode value = JSON.lookupNode(payload, extract.getPath().trim());
            if (JSON.hasValue(value)) {
                extracts.add(new EvidenceExtract(owned.ownerNodeId(), owned.head().evidenceId(),
                    owned.head().toolName(), extract.getKey(), extract.getPath().trim(), value));
            }
        }

        return extracts;
    }

    /**
     * 能力工具的证据：没有契约抽取项，整份报文作为一条，外部内容包裹标记。
     *
     * @param ctx   执行上下文
     * @param owned 带所属节点的证据
     * @return 一条抽取原文；不是能力工具或报文为空时为空列表
     */
    private List<EvidenceExtract> capabilityExtracts(ToolExecutionContext ctx, OwnedEvidence owned) {
        String toolName = owned.head().toolName();
        CapabilitySpec spec = capabilityCatalog.spec(toolName);
        if (Objects.isNull(spec)) {
            return List.of();
        }

        JsonNode payload = stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), owned.head().evidenceId());
        if (!JSON.hasValue(payload)) {
            return List.of();
        }

        return List.of(new EvidenceExtract(owned.ownerNodeId(), owned.head().evidenceId(), toolName, null,
            ROOT_PATH, presentable(toolName, payload)));
    }

    /**
     * 按 evidenceId 读原始报文，不做外部内容包裹。
     *
     * <pre>{@code
     * JsonNode body = evidenceReader.readable(ctx, evidenceId);
     * }</pre>
     *
     * @param ctx        当前工具执行上下文
     * @param evidenceId 证据标识；须在本节点或上游节点内
     * @return 报文；找不到证据时为缺失节点
     */
    public JsonNode readable(ToolExecutionContext ctx, String evidenceId) {
        // 回读按路径、分段和检索都走原文，包裹放到 present
        return stateFacade.payload(ctx.getFrame().turn(), ctx.getTaskId(), evidenceId);
    }

    /**
     * 按证据所属工具把内容包成给模型看的形态：外部内容加 {@code <external_content>}，其余原样。
     *
     * @param ctx        当前工具执行上下文
     * @param evidenceId 证据标识
     * @param content    待展示的节点
     * @return 给模型看的节点；找不到证据头时原样返回
     */
    public JsonNode present(ToolExecutionContext ctx, String evidenceId, JsonNode content) {
        // 用证据头上的工具名判断是否外部内容
        EvidenceHead head = headOf(ctx, evidenceId);
        return Objects.isNull(head) ? content : presentable(head.toolName(), content);
    }

    /**
     * 外部内容包成带标记的文本，其余原样返回。
     *
     * @param toolName 证据所属工具
     * @param payload  报文
     * @return 给模型看的报文
     */
    private JsonNode presentable(String toolName, JsonNode payload) {
        if (!capabilityCatalog.external(toolName)) {
            return payload;
        }

        String text = payload.isString() ? payload.asString() : JSON.obj2str(payload);
        return JsonNodeFactory.instance.stringNode(ExternalContent.wrap(toolName, text));
    }

    /**
     * 在本节点及上游节点中按 id 找证据头。
     *
     * @param ctx        当前工具执行上下文
     * @param evidenceId 证据标识
     * @return 证据头；找不到为 {@code null}
     */
    private @Nullable EvidenceHead headOf(ToolExecutionContext ctx, String evidenceId) {
        EvidenceHead own = findHead(ctx.scope().evidence(), evidenceId);
        if (Objects.nonNull(own)) {
            return own;
        }

        for (String owner : ctx.getGraph().upstream(ctx.getNodeId())) {
            EvidenceHead found = findHead(stateFacade.evidenceOf(ctx.getFrame().turn(), owner), evidenceId);
            if (Objects.nonNull(found)) {
                return found;
            }
        }

        return null;
    }

    /**
     * 在证据列表中按 id 找证据头。
     *
     * @param evidence   证据列表
     * @param evidenceId 证据标识
     * @return 证据头；找不到为 {@code null}
     */
    private static @Nullable EvidenceHead findHead(List<EvidenceHead> evidence, String evidenceId) {
        for (EvidenceHead head : evidence) {
            if (Objects.equals(head.evidenceId(), evidenceId)) {
                return head;
            }
        }

        return null;
    }

    /**
     * 按新的在前追加某节点的成功证据。
     *
     * @param heads 输出列表
     * @param owner 证据所属节点
     * @param all   该节点全部证据（按发生顺序）
     */
    private static void addNewestFirst(List<OwnedEvidence> heads, String owner, List<EvidenceHead> all) {
        for (int i = all.size() - 1; i >= 0; i--) {
            EvidenceHead head = all.get(i);
            if (isToolCallSuccess(head)) {
                heads.add(new OwnedEvidence(owner, head));
            }
        }
    }

    /**
     * 证据是否算工具调用成功。
     *
     * @param head 证据头
     * @return SUCCESS 且非业务失败
     */
    private static boolean isToolCallSuccess(EvidenceHead head) {
        if (head.status() != EvidenceStatus.SUCCESS) {
            return false;
        }

        return !Objects.equals(Boolean.FALSE, head.businessOk());
    }

    /**
     * 按抽取键取所属工具的 ExtractSpec。
     *
     * @param ctx   执行上下文
     * @param owned 带所属节点的证据
     * @param key   抽取键
     * @return 抽取声明；没有为 {@code null}
     */
    private static @Nullable ExtractSpec extractOf(ToolExecutionContext ctx, OwnedEvidence owned, String key) {
        ToolSpec tool = toolOf(ctx, owned.ownerNodeId(), owned.head().toolName());
        if (Objects.isNull(tool) || Collections.isEmpty(tool.getExtracts())) {
            return null;
        }

        for (ExtractSpec extract : tool.getExtracts()) {
            if (key.equals(extract.getKey())) {
                return extract;
            }
        }

        return null;
    }

    /**
     * 按证据所属节点的 skillKey 取 ToolSpec（上游节点用其自身契约）。
     *
     * @param ctx         执行上下文
     * @param ownerNodeId 证据所属节点
     * @param toolName    工具名；可空
     * @return 工具契约；找不到为 {@code null}
     */
    private static @Nullable ToolSpec toolOf(ToolExecutionContext ctx, String ownerNodeId, @Nullable String toolName) {
        if (Strings.isBlank(toolName)) {
            return null;
        }

        SkillContract skill = contractOf(ctx, ownerNodeId);
        if (Objects.isNull(skill)) {
            return null;
        }

        return skill.tool(toolName);
    }

    /**
     * 取证据所属节点的技能契约。
     *
     * @param ctx         执行上下文
     * @param ownerNodeId 证据所属节点
     * @return 技能契约；找不到为 {@code null}
     */
    private static @Nullable SkillContract contractOf(ToolExecutionContext ctx, String ownerNodeId) {
        if (Objects.equals(ownerNodeId, ctx.getNodeId())) {
            return ctx.contract();
        }

        TaskNode node = ctx.getGraph().find(ownerNodeId);
        if (Objects.isNull(node)) {
            return null;
        }

        Skill skill = ctx.getFrame().findSkill(node.getSkillKey());
        return Objects.isNull(skill) ? null : skill.contract();
    }

    /**
     * 带所属节点的证据。
     *
     * @param ownerNodeId 证据所在节点
     * @param head        证据摘要
     */
    public record OwnedEvidence(String ownerNodeId, EvidenceHead head) {

    }

    /**
     * 一条证据抽取项的原文。
     *
     * @param nodeId     所属节点
     * @param evidenceId 证据标识
     * @param tool       工具名
     * @param key        抽取键
     * @param path       报文路径
     * @param value      路径上的原值
     */
    public record EvidenceExtract(String nodeId, String evidenceId, String tool, @Nullable String key, String path,
                                  JsonNode value) {

    }

    /**
     * 取值结果。
     *
     * @param value  抽出的值
     * @param source EVIDENCE 来源
     */
    public record Hit(JsonNode value, Source source) {

    }
}
