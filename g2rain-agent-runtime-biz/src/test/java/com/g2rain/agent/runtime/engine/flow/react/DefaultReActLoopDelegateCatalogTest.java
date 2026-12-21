package com.g2rain.agent.runtime.engine.flow.react;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.GraphFrame;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskGraph;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.hydrate.Skill;
import com.g2rain.agent.runtime.domain.hydrate.SkillContract;
import com.g2rain.agent.runtime.domain.react.ReActLoopContext;
import com.g2rain.agent.runtime.domain.state.ConversationFence;
import com.g2rain.agent.runtime.domain.state.ModelCapacity;
import com.g2rain.agent.runtime.domain.state.dialogue.DialogueMessage;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.engine.model.ModelGateway;
import com.g2rain.agent.runtime.engine.state.DefaultNodeScope;
import com.g2rain.agent.runtime.engine.state.DefaultTurnScope;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.engine.state.TurnScopes;
import com.g2rain.agent.runtime.engine.tools.ToolInvoker;
import com.g2rain.agent.runtime.engine.tools.finish.NodeFinisher;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.event.StepEvents;
import com.g2rain.agent.runtime.i18n.RuntimeMessage;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.support.prompt.ReactPrompt;
import com.g2rain.agent.runtime.support.tool.BuiltinToolAction;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCallback;
import com.g2rain.agent.runtime.support.tool.BuiltinToolCategory;
import com.g2rain.model.nexus.enums.MessageRole;
import com.g2rain.model.nexus.schema.ChatCompletionChoice;
import com.g2rain.model.nexus.schema.ChatMessage;
import com.g2rain.model.nexus.vo.ChatCompletionResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultReActLoop} 委派目录：每技能一行，描述优先 semanticDesc。
 *
 * @author alpha
 * @since 2026/12/14
 */
class DefaultReActLoopDelegateCatalogTest {

    @Test
    void delegateCatalog_oneLinePerSkill_prefersSemanticDesc() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getReact().setMaxRounds(1);
        properties.getReact().setMaxNoProgressRounds(1);

        ModelGateway modelGateway = mock(ModelGateway.class);
        when(modelGateway.chat(any(), any(), any(), nullable(Integer.class), anyList())).thenReturn(assistantText());

        PromptAssembler.Round round = mock(PromptAssembler.Round.class);
        when(round.budget()).thenReturn(new PromptBudget(1, Integer.MAX_VALUE, 1));
        when(round.exhausted()).thenReturn(false);
        when(round.assemble()).thenReturn(mock(com.g2rain.model.nexus.dto.ChatCompletionRequest.class));
        when(round.assemble(anyInt())).thenReturn(mock(com.g2rain.model.nexus.dto.ChatCompletionRequest.class));
        PromptAssembler promptAssembler = mock(PromptAssembler.class);
        when(promptAssembler.prepare(any())).thenReturn(round);

        EvidenceReader evidenceReader = mock(EvidenceReader.class);
        when(evidenceReader.upstreamExtracts(any())).thenReturn(List.of());
        StepEvents stepEvents = mock(StepEvents.class);
        when(stepEvents.start(any(), any(), any(), any())).thenReturn("step");

        HistoryCompactor historyCompactor = mock(HistoryCompactor.class);
        when(historyCompactor.compact(any(), anyInt(), anyInt(), any(), any()))
            .thenAnswer(invocation -> invocation.getArgument(0));

        DefaultReActLoop loop = new DefaultReActLoop(properties, modelGateway, mock(ToolInvoker.class),
            mock(RuntimeStateFacade.class), promptAssembler, evidenceReader, stepEvents, mock(NodeFinisher.class),
            historyCompactor, mock(com.g2rain.agent.runtime.support.token.TokenMeter.class));

        SkillContract delegatable = new SkillContract();
        delegatable.setDelegatable(true);
        Skill withDesc = new Skill("lookup.address", "查地址", "按收货人查地址", null, delegatable, null);
        Skill nameOnly = new Skill("lookup.contact", "查联系人", null, null, delegatable, null);
        Skill current = new Skill("main.write", null, null, null, new SkillContract(), null);

        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        node.setSkillKey("main.write");
        node.setStatus(NodeStatus.RUNNING);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setCurrentNodeId("n1");
        ConversationFence fence = new ConversationFence("c1", "u1", "t1", 1L, "trace", 1L);
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            meta, graph, null, new HashMap<>(), null, new HashMap<>(), 60);
        // F6-4：预算按会话内模型容量取值
        turn.restoreModelCapacities(Map.of("m1", new ModelCapacity(32000, 4000, null, null)), "m1");
        DefaultNodeScope scope = new DefaultNodeScope(turn, "n1", Map.of(), Map.of(), Map.of(), new ArrayList<>(),
            new ArrayList<>(), 0, 0L);

        ToolDefinition definition = mock(ToolDefinition.class);
        when(definition.name()).thenReturn("builtin_node_delegate");
        when(definition.inputSchema()).thenReturn("{}");
        ToolCallback raw = mock(ToolCallback.class);
        when(raw.getToolDefinition()).thenReturn(definition);
        BuiltinToolCallback delegate = new BuiltinToolCallback(raw, BuiltinToolCategory.CONTROL,
            BuiltinToolAction.DELEGATE, RuntimeMessage.STEP_DELEGATE);

        GraphFrame frame = new GraphFrame(turn, List.of(current, withDesc, nameOnly), null, null, null, null, null);
        loop.run(new ReActLoopContext(frame, node, scope, new ArrayList<>(), List.of(delegate)));

        ArgumentCaptor<PromptAssembleRequest> request = ArgumentCaptor.forClass(PromptAssembleRequest.class);
        // oneRound 量一次 + callModel 再 prepare 一次
        verify(promptAssembler, atLeastOnce()).prepare(request.capture());
        String catalog = request.getValue().delegateCatalog();
        assertThat(catalog).isEqualTo(ModelHint.DELEGATE_CATALOG.text("skills", String.join("\n",
            ModelHint.DELEGATE_SKILL.text("key", "lookup.address", "desc", "按收货人查地址"),
            ModelHint.DELEGATE_SKILL.text("key", "lookup.contact", "desc", "查联系人"))));
    }

    @Test
    void userGoal_withTaskRequest_appendsAttachmentLines() {
        RuntimeProperties properties = new RuntimeProperties();
        properties.getReact().setMaxRounds(1);
        properties.getReact().setMaxNoProgressRounds(1);

        ModelGateway modelGateway = mock(ModelGateway.class);
        when(modelGateway.chat(any(), any(), any(), nullable(Integer.class), anyList())).thenReturn(assistantText());

        PromptAssembler.Round round = mock(PromptAssembler.Round.class);
        when(round.budget()).thenReturn(new PromptBudget(1, Integer.MAX_VALUE, 1));
        when(round.exhausted()).thenReturn(false);
        when(round.assemble()).thenReturn(mock(com.g2rain.model.nexus.dto.ChatCompletionRequest.class));
        when(round.assemble(anyInt())).thenReturn(mock(com.g2rain.model.nexus.dto.ChatCompletionRequest.class));
        PromptAssembler promptAssembler = mock(PromptAssembler.class);
        when(promptAssembler.prepare(any())).thenReturn(round);

        EvidenceReader evidenceReader = mock(EvidenceReader.class);
        when(evidenceReader.upstreamExtracts(any())).thenReturn(List.of());
        StepEvents stepEvents = mock(StepEvents.class);
        when(stepEvents.start(any(), any(), any(), any())).thenReturn("step");

        HistoryCompactor historyCompactor = mock(HistoryCompactor.class);
        when(historyCompactor.compact(any(), anyInt(), anyInt(), any(), any()))
            .thenAnswer(invocation -> invocation.getArgument(0));

        DefaultReActLoop loop = new DefaultReActLoop(properties, modelGateway, mock(ToolInvoker.class),
            mock(RuntimeStateFacade.class), promptAssembler, evidenceReader, stepEvents, mock(NodeFinisher.class),
            historyCompactor, mock(com.g2rain.agent.runtime.support.token.TokenMeter.class));

        TaskNode node = new TaskNode();
        node.setNodeId("n1");
        node.setSkillKey("main.write");
        node.setStatus(NodeStatus.RUNNING);
        TaskGraph graph = new TaskGraph();
        graph.setNodes(List.of(node));
        TaskMetadata meta = new TaskMetadata();
        meta.setTaskId("t1");
        meta.setCurrentNodeId("n1");
        meta.setRequest("根据这张图生成视频");
        ConversationFence fence = new ConversationFence("c1", "u1", "t1", 1L, "trace", 1L);
        DefaultTurnScope turn = TurnScopes.create(1L, 1L, "trace", fence, List.of(), List.of(), new HashMap<>(),
            meta, graph, null, new HashMap<>(), null, new HashMap<>(), 60);
        DialogueMessage user = DialogueMessage.userText("根据这张图生成视频", "trace");
        user.setAttachments(List.of(new Attachment(AttachmentType.IMAGE, "a.png", "一只猫", 9L)));
        turn.append(user);
        turn.restoreModelCapacities(Map.of("m1", new ModelCapacity(32000, 4000, null, null)), "m1");
        DefaultNodeScope scope = new DefaultNodeScope(turn, "n1", Map.of(), Map.of(), Map.of(), new ArrayList<>(),
            new ArrayList<>(), 0, 0L);

        GraphFrame frame = new GraphFrame(turn, List.of(), null, null, null, null, null);
        loop.run(new ReActLoopContext(frame, node, scope, new ArrayList<>(), List.of()));

        ArgumentCaptor<PromptAssembleRequest> request = ArgumentCaptor.forClass(PromptAssembleRequest.class);
        verify(promptAssembler, atLeastOnce()).prepare(request.capture());
        assertThat(request.getValue().userGoal()).isEqualTo("根据这张图生成视频"
            + ReactPrompt.USER_WITH_ATTACHMENT_SEP
            + ReactPrompt.ATTACHMENT_DESC_WITH_ID_LINE.formatted("a.png", 9L, "一只猫"));
    }

    private static ChatCompletionResponse assistantText() {
        ChatMessage message = new ChatMessage();
        message.setRole(MessageRole.ASSISTANT);
        message.setContent("done");
        ChatCompletionChoice choice = new ChatCompletionChoice();
        choice.setMessage(message);
        choice.setFinishReason("stop");
        ChatCompletionResponse response = new ChatCompletionResponse();
        response.setChoices(List.of(choice));
        return response;
    }
}
