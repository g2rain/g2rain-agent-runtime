package com.g2rain.agent.runtime.engine.tools.builtin;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.state.NodeNote;
import com.g2rain.agent.runtime.domain.state.NodeScope;
import com.g2rain.agent.runtime.domain.tool.ToolExecutionContext;
import com.g2rain.agent.runtime.engine.tools.OutputContractValidator;
import com.g2rain.agent.runtime.engine.tools.ToolExecutionContexts;
import com.g2rain.agent.runtime.engine.tools.ToolRejectedException;
import com.g2rain.agent.runtime.engine.tools.guard.EvidenceReader;
import com.g2rain.agent.runtime.engine.tools.guard.SourceVerifier;
import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.PlatformCatalog;
import com.g2rain.agent.runtime.support.token.TokenMeter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.node.JsonNodeFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link NodeBuiltinTools#stateSet}：保留键拒绝、普通键写入。
 *
 * @author alpha
 * @since 2026/12/10
 */
class NodeBuiltinToolsStateSetTest {

    private NodeBuiltinTools tools;

    private ToolContext toolContext;

    private NodeScope scope;

    @BeforeEach
    void setUp() {
        RuntimeProperties properties = new RuntimeProperties();
        tools = new NodeBuiltinTools(mock(OutputContractValidator.class), mock(EvidenceReader.class),
            mock(SourceVerifier.class), mock(PlatformCatalog.class), properties, new TokenMeter(properties));
        ToolExecutionContext ctx = mock(ToolExecutionContext.class);
        scope = mock(NodeScope.class);
        when(ctx.scope()).thenReturn(scope);
        toolContext = ToolExecutionContexts.toSpring(ctx);
    }

    /**
     * 写入保留键（如 awaiting）被拒。
     */
    @Test
    void stateSet_reservedKey_rejected() {
        assertThatThrownBy(() -> tools.stateSet(NodeNote.AWAITING.wire(),
            JsonNodeFactory.instance.stringNode("child"), toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).getErrorCode())
            .isEqualTo(RuntimeErrorCode.STATE_KEY_RESERVED.code());
    }

    /**
     * 便签键为空被拒。
     */
    @Test
    void stateSet_blankKey_rejected() {
        assertThatThrownBy(() -> tools.stateSet(" ", JsonNodeFactory.instance.stringNode("v"), toolContext))
            .isInstanceOf(ToolRejectedException.class)
            .extracting(ex -> ((ToolRejectedException) ex).getIndexArgs()[0])
            .isEqualTo(ModelHint.ARG_KEY_BLANK.text());
    }

    /**
     * 写入普通键成功。
     */
    @Test
    void stateSet_plainKey_writes() {
        NodeBuiltinTools.KeyResult result = tools.stateSet("draft", JsonNodeFactory.instance.stringNode("v1"),
            toolContext);

        assertThat(result.key()).isEqualTo("draft");
        verify(scope).memo("draft", "v1");
    }
}
