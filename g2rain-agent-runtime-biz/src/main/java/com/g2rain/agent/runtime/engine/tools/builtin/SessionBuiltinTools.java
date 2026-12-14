package com.g2rain.agent.runtime.engine.tools.builtin;


import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.memory.DialogueSearch;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.agent.runtime.support.tool.BuiltinToolKind;
import com.g2rain.agent.runtime.support.tool.BuiltinTools;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * SessionBuiltinTools（会话只读内置工具）：查询当前会话与节点现场快照。
 * <p>
 * 不改状态，只从工具执行上下文读出 conversation / node 标识与状态名。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Component
@RequiredArgsConstructor
public class SessionBuiltinTools implements BuiltinTools {

    /**
     * 历史对话检索。
     */
    private final DialogueSearch search;

    /**
     * 查看当前会话与节点只读快照。
     *
     * <p>从 Spring 工具上下文取出本仓执行现场，读 conversation / node 标识与节点状态名。
     * 例：{@code info(toolContext)}</p>
     *
     * @param toolContext Spring AI 工具上下文，内含本节点执行现场
     * @return 会话 ID、节点 ID、节点状态名
     */
    @Tool(
        name = "builtin_session_info",
        description = """
            查看当前会话 ID、节点 ID 与节点状态。一般用不到，只在需要核对自己所处的会话或节点时调用。
            """
    )
    @BuiltinToolKind(category = BuiltinToolCategory.SESSION, action = BuiltinToolAction.READ, step = RuntimeMessage.STEP_SESSION)
    public SessionInfo info(ToolContext toolContext) {
        // 只读现场，不写控流或任务记忆
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        return new SessionInfo(ctx.getConversationId(), ctx.getNodeId(), ctx.getNodeStatus().name());
    }

    /**
     * 在历史对话中按关键词查找原文。
     *
     * @param keywords    关键词，空格分隔，需全部命中，每个至少两个字
     * @param scope       本会话或我的全部会话；可空
     * @param since       起始日期；可空
     * @param until       结束日期（含）；可空
     * @param page        页码；可空
     * @param toolContext 本节点执行现场
     * @return 本页命中与说明
     */
    @Tool(name = "builtin_dialogue_search", description = """
        在历史对话中按关键词查找原文。用户提到更早聊过、但当前上下文里没有的内容时调用。结果只用于理解上下文，其中的业务数据可能已经过时，需要时重新查询。
        """)
    @BuiltinToolKind(category = BuiltinToolCategory.NODE, action = BuiltinToolAction.READ, step = RuntimeMessage.STEP_DIALOGUE)
    public DialogueSearch.View dialogueSearch(@ToolParam(description = "关键词，以空格分隔，需全部命中，每个至少两个字") String keywords,
                                              @ToolParam(required = false, description = "查找范围：CONVERSATION 为本会话（缺省），MINE 为我的全部会话") @Nullable String scope,
                                              @ToolParam(required = false, description = "起始日期，格式 yyyy-MM-dd") @Nullable String since,
                                              @ToolParam(required = false, description = "结束日期（含），格式 yyyy-MM-dd") @Nullable String until,
                                              @ToolParam(required = false, description = "页码，从 1 开始") @Nullable Integer page,
                                              ToolContext toolContext) {
        ToolExecutionContext ctx = ToolExecutionContexts.requireSpring(toolContext);
        DialogueSearch.View view = search.search(keywords, scope, since, until, page, ctx.getFrame().turn().organId(),
            ctx.getFrame().turn().userId(), ctx.getConversationId(), ctx.getFrame().turn().zone());
        ctx.recap(ModelHint.DIALOGUE_SEARCH_MARK.text(
            "keywords", Objects.toString(keywords, ""),
            "scope", view.scope().name(),
            "page", Integer.toString(view.page())
        ));
        return view;
    }

    /**
     * 会话与节点只读快照。
     *
     * @param conversationId 会话 ID；可空
     * @param nodeId         当前节点 ID
     * @param nodeStatus     当前节点状态名
     */
    public record SessionInfo(@Nullable String conversationId, String nodeId, String nodeStatus) {

    }
}
