package com.g2rain.agent.runtime.engine.flow.react;


import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.NodeNoteKey;
import com.g2rain.agent.runtime.support.PromptClock;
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
import com.g2rain.model.nexus.support.ChatCompletionRequests;
import com.g2rain.model.nexus.support.ChatMessages;
import com.g2rain.model.nexus.support.ChatTools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
     * 投影块工厂。
     */
    private final ReactProjectionFactory projectionFactory;

    /**
     * 运行时配置（投影总长度）。
     */
    private final RuntimeProperties runtimeProperties;

    /**
     * 当前日期，写入 system 提示词。
     */
    private final PromptClock promptClock;

    /**
     * 组装本轮模型请求：system + 投影 user + history + tools。
     *
     * @param request 组装入参
     * @return 聊天补全请求
     */
    @Override
    public ChatCompletionRequest assemble(PromptAssembleRequest request) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessages.system(ReactPrompt.TEXT.formatted(RequestLocale.tag(), promptClock.today())));
        String user = projectUser(request);
        messages.add(ChatMessages.user(user));

        if (Collections.isNotEmpty(request.historyMessages())) {
            messages.addAll(request.historyMessages());
        }

        List<ChatTool> chatTools = toChatTools(request.toolCallbacks());
        log.debug("[PromptAssembler] assemble nodeId={} historySize={} toolCount={} userChars={}",
            request.nodeId(),
            request.historyMessages().size(),
            chatTools.size(),
            user.length()
        );

        return ChatCompletionRequests.of().messages(messages).tools(chatTools).build();
    }

    /**
     * 将投影 record 序列化为带标签 JSON；数据块合计超出预算时逐条省略最早的条目，委派结果送达后清便签。
     *
     * <p>目标、手册、工具目录等固定说明不计入预算，始终保留；证据、上游结果、依赖产出、共享值、前情等数据块
     * 合计不超过 {@code workspaceSliceMaxChars}。超出时从优先级最低的数据块开始，每次省略一条最早的条目，
     * 每个数组至少保留最近一条，不丢整块。</p>
     *
     * @param request 组装入参
     * @return user 文本
     */
    private String projectUser(PromptAssembleRequest request) {
        int max = runtimeProperties.getReact().getWorkspaceSliceMaxChars();
        List<ReactProjection.TaggedBlock> blocks = projectionFactory.blocks(request);
        List<String> rendered = new ArrayList<>(blocks.size());
        List<DataBlock> dataBlocks = new ArrayList<>();
        List<Integer> dataSlots = new ArrayList<>();
        int dataChars = 0;
        for (ReactProjection.TaggedBlock taggedBlock : blocks) {
            if (!taggedBlock.budgeted()) {
                rendered.add(render(taggedBlock));
                continue;
            }

            DataBlock dataBlock = new DataBlock(taggedBlock.tag(), taggedBlock.payload(),
                runtimeProperties.getReact().getOmittedRefsMax(),
                ReactProjectionFactory.PRIOR_TAG.equals(taggedBlock.tag()));
            String text = dataBlock.render();
            dataBlocks.add(dataBlock);
            dataSlots.add(rendered.size());
            rendered.add(text);
            dataChars += text.length();
        }

        // 超出预算时从队尾（优先级最低）的数据块开始逐条省略，避免整块丢失
        int beforeTrim = dataChars;
        for (int i = dataBlocks.size() - 1; i >= 0 && dataChars > max; i--) {
            DataBlock dataBlock = dataBlocks.get(i);
            int slot = dataSlots.get(i);
            while (dataChars > max && dataBlock.trimOldest()) {
                String text = dataBlock.render();
                dataChars += text.length() - rendered.get(slot).length();
                rendered.set(slot, text);
            }
        }
        if (dataChars != beforeTrim) {
            Map<String, Integer> omitted = new LinkedHashMap<>();
            for (DataBlock dataBlock : dataBlocks) {
                if (dataBlock.omitted() > 0) {
                    omitted.put(dataBlock.tag(), dataBlock.omitted());
                }
            }
            Trace.at(TraceStage.REACT, "prompt_items_omitted")
                .kv("omitted", omitted)
                .kv("total", beforeTrim)
                .kv("kept", dataChars)
                .kv("max", max)
                .warn();
        }

        // 委派结果是一次性便签：确认进入最终提示词后才清
        if (blocks.stream().anyMatch(block -> ReactProjectionFactory.DELEGATE_RESULT_TAG.equals(block.tag()))) {
            request.node().note(NodeNoteKey.DELEGATE_RESULT, null);
        }
        return String.join("", rendered);
    }

    /**
     * {@code <tag>{json}</tag>} 一块；json 来自 record 序列化。
     *
     * @param block 投影块
     * @return 带标签文本，末尾换行
     */
    private static String render(ReactProjection.TaggedBlock block) {
        return "<" + block.tag() + ">" + JSON.obj2str(block.payload()) + "</" + block.tag() + ">\n";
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
            return JSON.str2obj(EMPTY_OBJ_SCHEMA, JsonNode.class);
        }

        try {
            return JSON.str2obj(inputSchema, JsonNode.class);
        } catch (RuntimeException ex) {
            log.error("failed to parse schema", ex);
            // 非法 schema 退回空对象：模型接口要的是对象，原文字符串会让整次调用失败
            return JSON.str2obj(EMPTY_OBJ_SCHEMA, JsonNode.class);
        }
    }
}
