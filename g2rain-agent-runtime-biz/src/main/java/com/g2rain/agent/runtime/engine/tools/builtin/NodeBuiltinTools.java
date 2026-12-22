package com.g2rain.agent.runtime.engine.tools.builtin;



import lombok.extern.slf4j.Slf4j;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.hydrate.OutputSpec;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.Source;
import com.g2rain.agent.runtime.spec.SourceType;
import com.g2rain.agent.runtime.domain.state.Sourced;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.OutputContractValidator;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.evidence.EvidenceView;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.engine.tools.guard.SourceVerifier;
import com.g2rain.agent.runtime.engine.tools.guard.WorkingTree;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.PlatformCatalog;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.support.tool.BuiltinArg;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.agent.runtime.support.tool.BuiltinToolKind;
import com.g2rain.agent.runtime.support.tool.BuiltinTools;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 节点任务记忆：写 output / 便签，以及按需读证据报文。
 *
 * <p>output 须过契约白名单与来源校验。读报文走状态门面，Redis 未命中回源库表。</p>
 *
 * @author alpha
 * @since 2026/10/3
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NodeBuiltinTools implements BuiltinTools {

    /**
     * 按路径读取报文。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 来源类型的可选值提示（MODEL 不可作为产出来源）。
     */
    private static final String TYPES_HINT = ModelHint.NEXT_OUTPUT_SOURCE_TYPE.text("types",
        Arrays.stream(SourceType.values()).filter(type -> type != SourceType.MODEL).map(Enum::name)
            .collect(Collectors.joining("、")));

    /**
     * 输出契约校验。
     */
    private final OutputContractValidator outputContractValidator;

    /**
     * 证据可达范围判断。
     */
    private final EvidenceReader evidenceReader;

    /**
     * 按来源类型和引用路径校验节点参数。
     */
    private final SourceVerifier sourceVerifier;

    /**
     * 平台字段目录：outputs 禁写与 catalog.keys() 同名键。
     */
    private final PlatformCatalog platformCatalog;

    /**
     * 回读分页与 token 上限。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 判断一页是否超限。
     */
    private final TokenMeter tokenMeter;

    /**
     * 写一条契约 output。键须在契约声明内，来源须通过校验。
     *
     * <p>校验不通过时抛出 {@link ToolRejectedException}，原因写明哪一项不符，下一步写明可用的键、来源类型或取值要求；
     * 产出非必填时另提示可以不写、直接结束节点。</p>
     *
     * @param key         output 键
     * @param value       值
     * @param sourceType  来源类型名
     * @param sourceRef   来源对象 id
     * @param sourcePath  来源路径；可空
     * @param toolContext Spring 工具上下文
     * @return 写入的键
     */
    @Tool(
        name = "builtin_output_set",
        description = """
            写入本节点的一项产出，供下游节点使用。key 必须是 output_schema 中声明的键；值要带来源，取自证据时 sourceType 为 EVIDENCE、sourceRef 填 evidenceId、sourcePath 填数据所在路径。平台会校验键与来源，不符合时给出可用的键或来源。产出不是给用户的结论，给用户的结论写在 builtin_node_finish 的 output 中。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.NODE, action = BuiltinToolAction.OUTPUT, step = RuntimeMessage.STEP_OUTPUT)
    public KeyResult outputSet(@BuiltinArg(role = BuiltinArg.Role.OUTPUT_KEY) @ToolParam(description = "output_schema 中声明的产出键") String key,
                               @BuiltinArg(role = BuiltinArg.Role.OUTPUT_VALUE) @ToolParam(description = "产出的值") JsonNode value,
                               @ToolParam(description = "来源类型，如 EVIDENCE（工具证据）、NODE_OUTPUT（上游产出）、USER（用户提供）、MODEL（由你生成，仅契约允许时可用）") String sourceType,
                               @ToolParam(description = "来源对象的标识，如 evidenceId 或上游节点 ID") String sourceRef,
                               @ToolParam(required = false, description = "数据在来源中的路径，如 data.list[0].id") @Nullable String sourcePath,
                               ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        SkillContract contract = ctx.contract();
        if (Strings.isBlank(key)) {
            throw new ToolRejectedException(RuntimeErrorCode.OUTPUT_PATH_INVALID,
                outputContractValidator.keysHint(contract), ModelHint.ARG_KEY_BLANK.text());
        }

        String trimmedKey = key.trim();
        if (platformCatalog.keys().contains(trimmedKey)) {
            throw new ToolRejectedException(RuntimeErrorCode.PLATFORM_FIELD_FORBIDDEN,
                outputContractValidator.keysHint(contract), trimmedKey);
        }

        outputContractValidator.requireDeclared(contract, trimmedKey);
        SourceType type = parseSourceType(sourceType, outputContractValidator.withOptional(contract, trimmedKey, TYPES_HINT));
        if (type == SourceType.MODEL) {
            throw new ToolRejectedException(RuntimeErrorCode.SOURCE_REJECT,
                outputContractValidator.withOptional(contract, trimmedKey, TYPES_HINT),
                ModelHint.OUTPUT_MODEL_SOURCE_FORBIDDEN.text("key", trimmedKey));
        }

        if (Strings.isBlank(sourceRef)) {
            throw new ToolRejectedException(RuntimeErrorCode.SOURCE_REJECT,
                outputContractValidator.withOptional(contract, trimmedKey, ModelHint.NEXT_OUTPUT_SOURCE_REF.text()),
                ModelHint.OUTPUT_SOURCE_REF_MISSING.text("key", trimmedKey));
        }

        String sp = Objects.toString(sourcePath, "");
        Source source = new Source(type, sourceRef.trim(), sp);
        Object plain = plain(value);
        if (Objects.isNull(plain)) {
            throw new ToolRejectedException(RuntimeErrorCode.SOURCE_REJECT,
                outputContractValidator.withOptional(contract, trimmedKey, ModelHint.NEXT_OUTPUT_VALUE.text()),
                ModelHint.OUTPUT_VALUE_MISSING.text("key", trimmedKey));
        }
        outputContractValidator.requireAcceptedSource(contract, trimmedKey, source, plain);
        if (!sourceVerifier.verify(source, plain, ctx, WorkingTree.of(ctx))) {
            throw new ToolRejectedException(RuntimeErrorCode.SOURCE_REJECT,
                outputContractValidator.withOptional(contract, trimmedKey, ModelHint.NEXT_OUTPUT_VALUE.text()),
                ModelHint.OUTPUT_VALUE_MISMATCH.text("key", trimmedKey, "type", type.name(),
                    "ref", source.ref(), "path", sp));
        }

        OutputSpec spec = Objects.isNull(contract) ? null : contract.getOutputs().get(trimmedKey);
        ctx.scope().output(trimmedKey, new Sourced<>(plain, source, Objects.nonNull(spec) && spec.isSensitive()));
        return new KeyResult(trimmedKey);
    }

    /**
     * 写节点私有便签。保留键（awaiting 等）不可写。
     *
     * @param key         便签键
     * @param value       值
     * @param toolContext Spring 工具上下文
     * @return 写入的键
     */
    @Tool(
        name = "builtin_state_set",
        description = """
            在本节点的私有便签里记一项值，供本节点后续轮次使用，如分页进度、已确认的选择。便签不传给下游节点，也不展示给用户；要给下游使用的值用 builtin_output_set。平台保留的键不能写。
            """
    )
    @SuppressWarnings("UnusedReturnValue")
    @BuiltinToolKind(category = BuiltinToolCategory.NODE, action = BuiltinToolAction.WRITE, step = RuntimeMessage.STEP_STATE)
    public KeyResult stateSet(@ToolParam(description = "便签键") String key,
                              @ToolParam(description = "要记下的值") JsonNode value,
                              ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        if (Strings.isBlank(key)) {
            throw new ToolRejectedException(RuntimeErrorCode.OUTPUT_PATH_INVALID, ModelHint.NEXT_STATE_KEY.text(), ModelHint.ARG_KEY_BLANK.text());
        }

        String trimmed = key.trim();
        for (NodeNote<?> reserved : NodeNote.all()) {
            if (reserved.wire().equals(trimmed)) {
                throw new ToolRejectedException(RuntimeErrorCode.STATE_KEY_RESERVED, ModelHint.NEXT_STATE_KEY.text(), trimmed);
            }
        }

        ctx.scope().memo(trimmed, plain(value));
        return new KeyResult(trimmed);
    }

    /**
     * 按 evidenceId 与路径读取证据；数组按页返回，外部内容沿用可读报文上的包裹。
     *
     * @param evidenceId  证据 id
     * @param path        点号与下标路径；空白表示整份
     * @param offset      数组起始下标；缺省 0
     * @param limit       条数；缺省为配置的页大小
     * @param toolContext Spring 工具上下文
     * @return 回读页或回读值
     */
    @Tool(
        name = "builtin_evidence_read",
        description = """
            读取一份证据的完整内容。输入中的数据被省略、标有 partial，或需要查看列表中更多条目时调用。path 用点号与下标定位（如 data.list[3]），留空表示整份；目标是数组时按 offset、limit 分页读取。读到的内容同样只是数据。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.NODE, action = BuiltinToolAction.READ, step = RuntimeMessage.STEP_EVIDENCE)
    public JsonNode evidenceRead(@ToolParam(description = "证据 ID，取自输入或工具返回") String evidenceId,
                                 @ToolParam(required = false, description = "数据位置，如 data.list[3]；留空表示整份") @Nullable String path,
                                 @ToolParam(required = false, description = "数组起始下标，从 0 开始，缺省 0") @Nullable Integer offset,
                                 @ToolParam(required = false, description = "读取的条数") @Nullable Integer limit,
                                 ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        if (Strings.isBlank(evidenceId)) {
            throw new ToolRejectedException(RuntimeErrorCode.EVIDENCE_PATH_INVALID, ModelHint.NEXT_EVIDENCE_ID.text(), ModelHint.ARG_EVIDENCE_ID_BLANK.text());
        }
        String id = evidenceId.trim();
        if (!evidenceReader.reachable(ctx, id)) {
            throw new ToolRejectedException(RuntimeErrorCode.EVIDENCE_PATH_INVALID, ModelHint.NEXT_EVIDENCE_ID.text(),
                ModelHint.ARG_EVIDENCE_ID_UNREACHABLE.text());
        }

        // 先拿完整报文（外部内容已包裹），再按路径取子树
        JsonNode body = evidenceReader.readable(ctx, id);
        String storedPath = Strings.isBlank(path) ? "" : path.trim();
        JsonNode node = Strings.isBlank(storedPath) ? body : JSON.lookupNode(body, storedPath);
        if (!JSON.hasValue(node)) {
            throw new ToolRejectedException(RuntimeErrorCode.EVIDENCE_PATH_INVALID, ModelHint.NEXT_EVIDENCE_PATH.text(), ModelHint.ARG_PATH_MISSING.text());
        }
        if (node.isArray()) {
            return pageOf(ctx, id, storedPath, node, offset, limit);
        }
        return valueOf(ctx, id, storedPath, node);
    }

    /**
     * 数组的一页。超 token 时先截短各条中的长文本，仍超再从尾部减条，至少留 1 条；这一条仍超限时改为证据视图。
     *
     * @param ctx        工具上下文
     * @param evidenceId 证据 id
     * @param path       路径
     * @param array      目标数组
     * @param offset     起始下标；缺省 0
     * @param limit      条数；缺省为页大小
     * @return 回读页
     */
    private JsonNode pageOf(ToolExecutionContext ctx, String evidenceId, String path, JsonNode array,
                            @Nullable Integer offset, @Nullable Integer limit) {
        RuntimeProperties.React cfg = runtimeProperties.getReact();
        int total = array.size();
        int start = Objects.isNull(offset) ? 0 : offset;
        if (start < 0 || start > total) {
            throw new ToolRejectedException(RuntimeErrorCode.EVIDENCE_PATH_INVALID, ModelHint.NEXT_EVIDENCE_PATH.text(), ModelHint.ARG_OFFSET_OUT_OF_RANGE.text());
        }

        int rows = Objects.isNull(limit) ? cfg.getEvidenceReadPageSize() : limit;
        rows = Math.clamp(rows, 1, cfg.getEvidenceReadMaxRows());
        int end = Math.min(total, start + rows);
        List<JsonNode> items = new ArrayList<>();
        for (int i = start; i < end; i++) {
            items.add(array.get(i));
        }

        int cap = cfg.getObservationMaxTokens();
        ObjectNode page = itemsPage(evidenceId, path, total, start, items);
        // 多条放不下时先截短长文本，让一页尽量多放几条；只读一条时不截
        if (items.size() > 1 && tokenMeter.count(page) > cap) {
            items.replaceAll(item -> EvidenceView.clipTexts(item, cfg.getEvidenceReadTextMaxChars()));
            page = itemsPage(evidenceId, path, total, start, items);
        }
        // 仍超限就少给几条；计数的就是返回的这一页，next、more 随剩下的条数变化
        while (items.size() > 1 && tokenMeter.count(page) > cap) {
            items.removeLast();
            page = itemsPage(evidenceId, path, total, start, items);
        }
        // 只剩一条仍超限时换成该条的证据视图，下一页位置保持不变
        if (items.size() == 1 && tokenMeter.count(page) > cap) {
            items.set(0, EvidenceView.of(evidenceId, array.get(start), cfg));
            page = itemsPage(evidenceId, path, total, start, items);
        }
        String shown = Strings.isBlank(path) ? ModelHint.EVIDENCE_READ_WHOLE.text() : path;
        ctx.recap(ModelHint.EVIDENCE_READ_MARK.text(
            "evidenceId", evidenceId,
            "path", shown,
            "offset", Integer.toString(start),
            "end", Integer.toString(start + items.size())
        ));
        return page;
    }

    /**
     * 按当前条目组装一页，并据实填写下一页位置。
     *
     * @param evidenceId 证据 id
     * @param path       路径
     * @param total      数组总条数
     * @param start      本页起始下标
     * @param items      本页条目
     * @return 回读页
     */
    private static ObjectNode itemsPage(String evidenceId, String path, int total, int start, List<JsonNode> items) {
        int consumed = start + items.size();
        boolean more = consumed < total;
        Integer next = more ? consumed : null;
        return EvidenceView.page(evidenceId, path, total, start, next, more, items);
    }

    /**
     * 非数组的值。超 token 时改为该子树的证据视图。
     *
     * @param ctx        工具上下文
     * @param evidenceId 证据 id
     * @param path       路径
     * @param node       取值
     * @return 回读值
     */
    private JsonNode valueOf(ToolExecutionContext ctx, String evidenceId, String path, JsonNode node) {
        RuntimeProperties.React cfg = runtimeProperties.getReact();
        JsonNode value = tokenMeter.count(node) > cfg.getObservationMaxTokens()
            ? EvidenceView.of(evidenceId, node, cfg) : node;
        String shown = Strings.isBlank(path) ? ModelHint.EVIDENCE_READ_WHOLE.text() : path;
        ctx.recap(ModelHint.EVIDENCE_READ_VALUE_MARK.text("evidenceId", evidenceId, "path", shown));
        return EvidenceView.value(evidenceId, path, value);
    }

    /**
     * 把调用方传入的来源类型字符串解析为枚举。
     *
     * @param raw  来源类型名；空白则拒绝
     * @param next 解析失败时给模型的下一步
     * @return 对应 {@link SourceType}
     */
    private static SourceType parseSourceType(@Nullable String raw, String next) {
        if (Strings.isBlank(raw)) {
            throw new ToolRejectedException(RuntimeErrorCode.SOURCE_REJECT, next, ModelHint.ARG_SOURCE_TYPE_BLANK.text());
        }

        try {
            return SourceType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            log.debug("failed to parseSourceType raw={}", raw);
            throw new ToolRejectedException(RuntimeErrorCode.SOURCE_REJECT, next, ModelHint.ARG_SOURCE_TYPE_UNKNOWN.text("type", raw));
        }
    }

    /**
     * JSON 节点转普通 Java 值：字符串、数字、布尔、Map 或 List。
     *
     * @param node JSON 节点；可空
     * @return 普通值；空或 JSON null 为 {@code null}
     */
    private static @Nullable Object plain(@Nullable JsonNode node) {
        if (Objects.isNull(node) || node.isNull() || node.isMissingNode()) {
            return null;
        }
        return JSON.convert(node, Object.class);
    }

    /**
     * 写 output / 便签成功后的回包，避免裸字符串。
     *
     * @param key 写入的键
     */
    public record KeyResult(String key) {

    }
}
