package com.g2rain.agent.runtime.engine.flow.react;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.engine.media.TurnMediaSupport;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.agent.runtime.support.RequestLocale;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.schema.ChatTool;
import com.g2rain.model.nexus.schema.ContentPart;
import com.g2rain.model.nexus.support.ChatCompletionRequests;
import com.g2rain.model.nexus.support.ChatMessages;
import com.g2rain.model.nexus.support.ChatTools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * DefaultPromptAssembler：把当前节点现场组装成 ReAct 模型请求。
 *
 * <p>system = {@link ReactPrompt}；user = 投影 record 序列化后的带标签 JSON；再拼 history + tools[]。
 *
 * @author alpha
 * @since 2026/8/21
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DefaultPromptAssembler implements PromptAssembler {

    /**
     * 将投影块序列化为带标签 JSON。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 缺参时的空 object schema。
     */
    private static final String EMPTY_OBJ_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

    /**
     * 固定部分已经占满窗口。
     */
    private static final String EVENT_BUDGET_EXHAUSTED = "budget_exhausted";

    /**
     * 轨迹：固定部分 token。
     */
    private static final String FIXED = "fixed";

    /**
     * 轨迹：上下文窗口。
     */
    private static final String WINDOW = "window";

    /**
     * 投影块工厂。
     */
    private final ReactProjectionFactory projectionFactory;

    /**
     * 运行时配置：窗口和预算比例。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 当前日期，写入 system 提示词。
     */
    private final PromptClock promptClock;

    /**
     * token 估算：固定部分和数据块都按它计数。
     */
    private final TokenMeter tokenMeter;

    /**
     * 形态 A 时给投影用户消息带上本轮媒体。
     */
    private final TurnMediaSupport turnMedia;

    /**
     * 投影与计预算一次，本轮 budget / exhausted / assemble 共用结果。
     *
     * @param request 组装入参
     * @return 本轮准备句柄
     */
    @Override
    public Round prepare(PromptAssembleRequest request) {
        return new PreparedRound(request, compute(request));
    }

    /**
     * 组装本轮模型请求：先算固定部分和预算，再按数据块预算裁剪，输出不超过预算。
     *
     * @param request 组装入参
     * @return 聊天补全请求
     */
    @Override
    public ChatCompletionRequest assemble(PromptAssembleRequest request) {
        return prepare(request).assemble();
    }

    /**
     * 用调用方给的数据块预算组装。超窗口重试时数据预算已经减半。
     *
     * @param request    组装入参
     * @param dataBudget 数据块 token 预算
     * @return 聊天补全请求
     */
    @Override
    public ChatCompletionRequest assemble(PromptAssembleRequest request, int dataBudget) {
        return prepare(request).assemble(dataBudget);
    }

    /**
     * 按当前固定部分计算三份 token 预算。历史不计入固定部分。
     *
     * @param request 组装入参
     * @return 数据块 / 历史 / 输出预算
     */
    @Override
    public PromptBudget measure(PromptAssembleRequest request) {
        return prepare(request).budget();
    }

    /**
     * 固定部分是否已经占满窗口（rest ≤ 0）。
     *
     * @param request 组装入参
     * @return 占满时为 {@code true}
     */
    @Override
    public boolean exhausted(PromptAssembleRequest request) {
        return prepare(request).exhausted();
    }

    /**
     * 投影一次，计固定部分，算出预算。不记轨迹。
     *
     * @param request 组装入参
     * @return 系统提示、投影块、工具定义和预算
     */
    private Prepared compute(PromptAssembleRequest request) {
        ZoneId zone = request.node().turn().zone();
        String system = ReactPrompt.TEXT.formatted(RequestLocale.tag(), promptClock.today(zone));
        List<ReactProjection.TaggedBlock> blocks = new ArrayList<>(projectionFactory.blocks(request));
        // 每轮都变，放在数据块最后
        blocks.add(new ReactProjection.TaggedBlock(ReactProjection.BlockTag.NOW, promptClock.now(zone)));
        List<ChatTool> tools = toChatTools(request.toolCallbacks());
        int fixed = fixedTokens(system, blocks, tools);
        RuntimeProperties.Capacity capacity = resolveCapacity(runtimeProperties.getCapacity(), request.capacity());
        RuntimeProperties.BudgetRatio ratio = runtimeProperties.getReact().getBudgetRatio();
        PromptBudget budget = PromptBudget.of(fixed, capacity, ratio);
        int rest = PromptBudget.rest(fixed, capacity, ratio);
        return new Prepared(system, blocks, tools, budget, rest, fixed, capacity.getContextWindowTokens());
    }

    /**
     * 按本次所用模型的容量合并窗口与预留输出；容量为空或字段为空时回落配置缺省值。
     *
     * @param fallback 配置缺省容量
     * @param capacity 会话内该模型的容量；可空
     * @return 本次预算使用的容量
     */
    static RuntimeProperties.Capacity resolveCapacity(RuntimeProperties.Capacity fallback,
                                                      @Nullable ModelCapacity capacity) {
        if (Objects.isNull(capacity)) {
            return fallback;
        }

        RuntimeProperties.Capacity resolved = new RuntimeProperties.Capacity();
        Integer window = capacity.contextWindow();
        resolved.setContextWindowTokens(Objects.nonNull(window) ? window : fallback.getContextWindowTokens());
        Integer maxTokens = capacity.maxTokens();
        int reserved = fallback.getReservedOutputTokens();
        if (Objects.nonNull(maxTokens)) {
            reserved = Math.min(maxTokens, reserved);
        }
        resolved.setReservedOutputTokens(reserved);
        resolved.setEstimateMargin(fallback.getEstimateMargin());
        return resolved;
    }

    /**
     * 固定部分：系统提示、非预算块、工具定义 JSON。拼成一段再计一次 token。
     *
     * @param system 系统提示
     * @param blocks 投影块
     * @param tools  工具定义
     * @return 固定部分 token
     */
    private int fixedTokens(String system, List<ReactProjection.TaggedBlock> blocks, List<ChatTool> tools) {
        StringBuilder text = new StringBuilder(system);
        for (ReactProjection.TaggedBlock block : blocks) {
            if (!block.budgeted()) {
                text.append(DataBlock.render(block.tag(), block.payload()));
            }
        }
        text.append(JSON.obj2str(tools));
        return tokenMeter.count(text.toString());
    }

    /**
     * 拼上用户投影和历史。输出预算只用来扣窗口，不写进请求。
     *
     * @param request    组装入参
     * @param prepared   已算好的固定部分和预算
     * @param dataBudget 数据块 token 预算
     * @return 聊天补全请求
     */
    private ChatCompletionRequest finish(PromptAssembleRequest request, Prepared prepared, int dataBudget) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessages.system(prepared.system()));
        String user = projectUser(prepared.blocks(), dataBudget);
        messages.add(ChatMessages.user(user));
        TurnScope scope = request.node().turn();
        // 形态 A：描述之外再带原图/原视频；形态 B 或没有媒体则保持纯文本
        if (turnMedia.preferFormA(scope, request.model())) {
            List<ContentPart> parts = turnMedia.mediaParts(scope);
            if (Collections.isNotEmpty(parts)) {
                messages.getLast().setParts(parts);
            }
        }

        if (Collections.isNotEmpty(request.historyMessages())) {
            messages.addAll(request.historyMessages());
        }

        log.debug("[PromptAssembler] assemble nodeId={} historySize={} toolCount={} userChars={}",
            request.nodeId(),
            request.historyMessages().size(),
            prepared.tools().size(),
            user.length()
        );

        return ChatCompletionRequests.of().messages(messages).tools(prepared.tools()).build();
    }

    /**
     * 将投影 record 序列化为带标签 JSON；数据块合计超出 token 预算时按标签声明缩减。
     *
     * <p>目标、手册、工具目录等固定说明不计入预算，始终保留；证据、上游结果、依赖产出、共享值、前情等数据块
     * 按 token 合计不超过数据块预算。超出时从优先级最低的数据块开始：可先换引用的块先从末尾换引用，
     * 仍超再按声明方向省略条目，每个数组至少保留一条。</p>
     *
     * @param blocks     投影块
     * @param dataBudget 数据块 token 预算
     * @return user 文本
     */
    private String projectUser(List<ReactProjection.TaggedBlock> blocks, int dataBudget) {
        int max = Math.max(0, dataBudget);
        List<String> rendered = new ArrayList<>(blocks.size());
        List<DataBlock> dataBlocks = new ArrayList<>();
        List<Integer> dataSlots = new ArrayList<>();
        int dataTokens = 0;
        RuntimeProperties.React react = runtimeProperties.getReact();
        for (ReactProjection.TaggedBlock taggedBlock : blocks) {
            if (!taggedBlock.budgeted()) {
                rendered.add(DataBlock.render(taggedBlock.tag(), taggedBlock.payload()));
                continue;
            }

            DataBlock dataBlock = new DataBlock(taggedBlock.tag(), taggedBlock.payload(),
                react.getOmittedRefsMax(), tokenMeter, react);
            String text = dataBlock.render();
            dataBlocks.add(dataBlock);
            dataSlots.add(rendered.size());
            rendered.add(text);
            // 用已渲染文本计数，避免再调 tokens() 重渲
            dataTokens += tokenMeter.count(text);
        }

        // 未超预算：不进入缩减，也不重渲核对
        if (dataTokens <= max) {
            return String.join("", rendered);
        }

        // 超出预算时从队尾（优先级最低）缩减；每条只累加 lastDelta，一遍后再每块渲染一次核对
        int beforeTrim = dataTokens;
        boolean progressed;
        do {
            progressed = false;
            for (int i = dataBlocks.size() - 1; i >= 0 && dataTokens > max; i--) {
                DataBlock dataBlock = dataBlocks.get(i);
                // 先换引用（标签声明时），再省略条目；循环中不重渲整块
                while (dataTokens > max && dataBlock.replaceWithRef()) {
                    dataTokens += dataBlock.lastDelta();
                    progressed = true;
                }
                while (dataTokens > max && dataBlock.omitEntry()) {
                    dataTokens += dataBlock.lastDelta();
                    progressed = true;
                }
            }
            // 差值可能有漂移：每块只渲染一次，用渲染结果计数
            int actual = 0;
            for (int i = 0, n = dataBlocks.size(); i < n; i++) {
                String text = dataBlocks.get(i).render();
                rendered.set(dataSlots.get(i), text);
                actual += tokenMeter.count(text);
            }
            dataTokens = actual;
        } while (dataTokens > max && progressed);

        if (dataTokens != beforeTrim) {
            Map<String, Integer> omitted = new LinkedHashMap<>();
            for (DataBlock dataBlock : dataBlocks) {
                if (dataBlock.omitted() > 0) {
                    omitted.put(dataBlock.tag().code(), dataBlock.omitted());
                }
            }
            Trace.at(TraceStage.REACT, "prompt_items_omitted")
                .kv("omitted", omitted)
                .kv("total", beforeTrim)
                .kv("kept", dataTokens)
                .kv("max", max)
                .warn();
        }
        return String.join("", rendered);
    }

    /**
     * 一次组装里算好的固定部分和预算。
     *
     * @param system 系统提示
     * @param blocks 投影块
     * @param tools  工具定义
     * @param budget 三份预算
     * @param rest   扣掉输出后剩余的 token
     * @param fixed  固定部分 token
     * @param window 本次实际使用的上下文窗口
     */
    private record Prepared(String system, List<ReactProjection.TaggedBlock> blocks, List<ChatTool> tools,
                            PromptBudget budget, int rest, int fixed, int window) {
    }

    /**
     * 本轮准备句柄：measure / exhausted / assemble 共用同一份投影。
     */
    private final class PreparedRound implements Round {

        /**
         * 组装入参。
         */
        private final PromptAssembleRequest request;

        /**
         * 投影与预算。
         */
        private final Prepared prepared;

        /**
         * 固定部分占满窗口的轨迹是否已经记过。
         */
        private boolean traced;

        private PreparedRound(PromptAssembleRequest request, Prepared prepared) {
            this.request = request;
            this.prepared = prepared;
        }

        @Override
        public PromptBudget budget() {
            return prepared.budget();
        }

        @Override
        public boolean exhausted() {
            return prepared.rest() <= 0;
        }

        @Override
        public ChatCompletionRequest assemble() {
            traceIfExhausted();
            return finish(request, prepared, prepared.budget().data());
        }

        @Override
        public ChatCompletionRequest assemble(int dataBudget) {
            traceIfExhausted();
            return finish(request, prepared, dataBudget);
        }

        /**
         * 固定部分占满窗口时记一条轨迹，本轮只记一次。
         */
        private void traceIfExhausted() {
            if (traced || prepared.rest() > 0) {
                return;
            }

            Trace.at(TraceStage.REACT, EVENT_BUDGET_EXHAUSTED)
                .kv(FIXED, prepared.fixed())
                .kv(WINDOW, prepared.window())
                .warn();
            traced = true;
        }
    }

    /**
     * 工具回调转模型侧 tools[] 定义。
     *
     * @param toolCallbacks 本节点工具
     * @return Chat tools
     */
    private static List<ChatTool> toChatTools(List<ToolCallback> toolCallbacks) {
        if (Collections.isEmpty(toolCallbacks)) {
            return List.of();
        }

        return toolCallbacks.stream()
            .map(ToolCallback::getToolDefinition)
            .map(def -> ChatTools.function(def.name())
                .description(def.description())
                .parameters(parseSchema(def.inputSchema()))
                .build()
            ).toList();
    }

    /**
     * 解析工具入参 schema；缺省或非法时兜底，避免整次组装失败。
     *
     * @param inputSchema 工具入参 schema 字符串
     * @return 解析结果；缺省或非法时为空对象 schema
     */
    private static JsonNode parseSchema(String inputSchema) {
        if (Strings.isBlank(inputSchema)) {
            return JSON.parse(EMPTY_OBJ_SCHEMA);
        }

        try {
            return JSON.parse(inputSchema);
        } catch (RuntimeException ex) {
            log.error("failed to parse schema", ex);
            // 非法 schema 退回空对象：模型接口要的是对象，原文字符串会让整次调用失败
            return JSON.parse(EMPTY_OBJ_SCHEMA);
        }
    }
}
