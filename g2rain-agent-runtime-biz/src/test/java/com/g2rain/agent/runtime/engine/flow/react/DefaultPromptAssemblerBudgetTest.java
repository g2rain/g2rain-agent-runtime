package com.g2rain.agent.runtime.engine.flow.react;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.support.PromptClock;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.model.nexus.dto.ChatCompletionRequest;
import com.g2rain.model.nexus.enums.MessageRole;
import com.g2rain.model.nexus.schema.ChatMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link DefaultPromptAssembler} 数据预算：固定说明不计入，数据块超出时逐条省略最早的条目。
 *
 * @author alpha
 * @since 2026/12/1
 */
class DefaultPromptAssemblerBudgetTest {

    @AfterEach
    void resetTrace() {
        Trace.bind(new RuntimeProperties.Tracing());
    }

    /** 固定说明再长也不计入预算，数据块在预算内时原样保留。 */
    @Test
    void fixedBlocks_notBudgeted() {
        String user = assemble(false, List.of(
            new ReactProjection.TaggedBlock(ReactProjection.BlockTag.NODE_GOAL, Map.of("manual", "m".repeat(1000))),
            new ReactProjection.TaggedBlock(ReactProjection.BlockTag.PRIOR, Map.of("tasks", List.of("t1", "t2")))
        ));

        assertThat(user).contains("m".repeat(1000)).contains("<prior>{\"tasks\":[\"t1\",\"t2\"]}</prior>");
    }

    /** 对象块超出预算：从数组中最早的条目开始省略，保留最近一条，并记下省略条数。 */
    @Test
    void objectBlock_trimsOldestKeepsLatest() {
        Trace.bind(new RuntimeProperties.Tracing());
        Logger logger = (Logger) LoggerFactory.getLogger("g2rain.agent.trace");
        Level previous = logger.getLevel();
        logger.setLevel(Level.WARN);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String user = assemble(true, List.of(
                new ReactProjection.TaggedBlock(ReactProjection.BlockTag.PRIOR,
                    Map.of("tasks", List.of("a".repeat(30), "b".repeat(30), "c".repeat(10))))
            ));

            assertThat(user).contains("c".repeat(10)).doesNotContain("a".repeat(30)).contains("\"omitted\":");
            assertThat(appender.list.stream().map(ILoggingEvent::getFormattedMessage))
                .anyMatch(line -> line.contains("prompt_items_omitted") && line.contains("prior="));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previous);
        }
    }

    /** 数组块超出预算：省略后改写为 omitted + items，最近一条保留。 */
    @Test
    void arrayBlock_wrapsItems() {
        String user = assemble(true, List.of(
            new ReactProjection.TaggedBlock(ReactProjection.BlockTag.EVIDENCE_DIGEST,
                List.of("x".repeat(40), "y".repeat(5)))
        ));

        assertThat(user).contains("<evidence_digest>{\"omitted\":1,\"items\":[\"yyyyy\"]}</evidence_digest>");
    }

    /** 每个数组都只剩一条时不再省略，块不丢失。 */
    @Test
    void lastItem_neverDropped() {
        String user = assemble(true, List.of(
            new ReactProjection.TaggedBlock(ReactProjection.BlockTag.PRIOR, Map.of("tasks", List.of("z".repeat(50))))
        ));

        assertThat(user).contains("z".repeat(50));
    }

    /**
     * @param tight  窗口只留 1 个 token，数据块预算为 0，每个数组裁到最近一条
     * @param blocks 投影块
     * @return user 文本
     */
    private static String assemble(boolean tight, List<ReactProjection.TaggedBlock> blocks) {
        ReactProjectionFactory factory = mock(ReactProjectionFactory.class);
        when(factory.blocks(any())).thenReturn(blocks);
        RuntimeProperties properties = new RuntimeProperties();
        properties.getCapacity().setEstimateMargin(0);
        if (tight) {
            properties.getCapacity().setContextWindowTokens(1);
            properties.getCapacity().setReservedOutputTokens(1);
        }
        TokenMeter tokenMeter = new TokenMeter(properties);
        DefaultPromptAssembler assembler = new DefaultPromptAssembler(factory, properties, new PromptClock(),
            tokenMeter, mock(com.g2rain.agent.runtime.engine.media.TurnMediaSupport.class));
        NodeScope node = mock(NodeScope.class);
        when(node.nodeId()).thenReturn("n1");
        TurnScope turn = mock(TurnScope.class);
        when(turn.zone()).thenReturn(ZoneId.systemDefault());
        when(node.turn()).thenReturn(turn);
        PromptAssembleRequest request = new PromptAssembleRequest(List.of(), List.of(), node, "n1", List.of(),
            null, null, null, null, null, null, null, null, false, List.of(), null, null);

        ChatCompletionRequest completion = assembler.assemble(request);
        // system 也带 </tag>，按角色取首条 user
        return completion.getMessages().stream()
            .filter(message -> message.getRole() == MessageRole.USER)
            .map(ChatMessage::getContent)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse("");
    }
}
