package com.g2rain.agent.runtime.engine.flow.finalize;

import com.g2rain.agent.runtime.config.RuntimeProperties;
import com.g2rain.agent.runtime.domain.graph.NodeStatus;
import com.g2rain.agent.runtime.domain.graph.TaskNode;
import com.g2rain.agent.runtime.domain.state.TurnScope;
import com.g2rain.agent.runtime.domain.state.task.TaskMetadata;
import com.g2rain.agent.runtime.domain.task.TableRef;
import com.g2rain.agent.runtime.engine.TurnContext;
import com.g2rain.agent.runtime.engine.state.RuntimeStateFacade;
import com.g2rain.agent.runtime.spi.Attachment;
import com.g2rain.agent.runtime.spi.AttachmentType;
import com.g2rain.agent.runtime.support.trace.Trace;
import com.g2rain.agent.runtime.support.trace.TraceStage;
import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;

/**
 * 把未委派且已完成节点引用的证据渲染成表格附件。
 *
 * <p>行数据只来自完整证据。读不到证据时跳过该表并记下轨迹，不中断收口。</p>
 *
 * @author alpha
 * @since 2026/12/8
 */
@Component
@RequiredArgsConstructor
public class TableRenderer {

    /**
     * 证据读不到时的轨迹事件。
     */
    private static final String EVENT_TABLE_MISSING = "table_missing";

    /**
     * 轨迹字段：节点 id。
     */
    private static final String KEY_NODE_ID = "nodeId";

    /**
     * 轨迹字段：证据 id。
     */
    private static final String KEY_EVIDENCE_ID = "evidenceId";

    /**
     * 附件正文编解码。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 证据报文读取。
     */
    private final RuntimeStateFacade stateFacade;

    /**
     * 行数与字符上限。
     */
    private final RuntimeProperties properties;

    /**
     * 把本轮可展示的表格挂到回复上。
     *
     * @param ctx 本轮上下文
     */
    public void attach(TurnContext ctx) {
        TurnScope turn = ctx.getTurn();
        String taskId = turn.task().map(TaskMetadata::getTaskId).orElse(null);
        List<TaskNode> nodes = Objects.requireNonNullElse(turn.graph().getNodes(), List.of());
        int maxChars = properties.getAttachment().getMaxChars();
        int rowMax = properties.getAttachment().getTableRowsMax();
        int room = properties.getAttachment().getMaxPerTurn() - turn.attachments().size();
        for (TaskNode node : nodes) {
            if (room <= 0) {
                return;
            }
            if (node.getStatus() != NodeStatus.DONE || node.getDelegateDepth() > 0) {
                continue;
            }
            List<TableRef> refs = node.getResultTables();
            for (TableRef ref : refs) {
                if (room <= 0) {
                    return;
                }
                if (Strings.isBlank(ref.evidenceId())) {
                    continue;
                }
                if (render(turn, taskId, node.getNodeId(), ref, rowMax, maxChars)) {
                    room--;
                }
            }
        }
    }

    /**
     * 渲染一张表并挂上；证据读不到或正文放不下时不挂。
     *
     * @param turn     本轮视图
     * @param taskId   任务 id；可空
     * @param nodeId   节点 id
     * @param ref      表格引用
     * @param rowMax   行数上限
     * @param maxChars 正文字符上限
     * @return 已挂上为 {@code true}
     */
    private boolean render(TurnScope turn, @Nullable String taskId, String nodeId, TableRef ref, int rowMax, int maxChars) {
        if (Strings.isBlank(taskId)) {
            missing(nodeId, ref.evidenceId());
            return false;
        }
        JsonNode at = TableMaterial.locate(stateFacade.payload(turn, taskId, ref.evidenceId()), ref.path());
        if (TableMaterial.notTabular(at)) {
            missing(nodeId, ref.evidenceId());
            return false;
        }
        String content = fit(TableMaterial.content(Objects.requireNonNull(at), ref.columns(), rowMax), maxChars);
        if (Objects.isNull(content)) {
            return false;
        }
        turn.attach(new Attachment(AttachmentType.TABLE, Strings.defaultIfBlank(ref.title(), ""), content));
        return true;
    }

    /**
     * 在 {@code [0, 行数]} 里二分，取序列化后不超过字符上限的最大行数。{@code total} 保持真实行数。
     *
     * @param content  按行数上限截过的正文
     * @param maxChars 字符上限
     * @return 序列化后的正文；0 行仍放不下时为 {@code null}
     */
    private static @Nullable String fit(TableMaterial.Content content, int maxChars) {
        List<List<String>> rows = content.rows();
        int low = 0;
        int high = rows.size();
        String fitted = null;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            String json = JSON.obj2str(new TableMaterial.Content(content.columns(), rows.subList(0, mid), content.total()));
            if (json.length() <= maxChars) {
                fitted = json;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return fitted;
    }

    /**
     * 记下读不到的表格。
     *
     * @param nodeId     节点 id
     * @param evidenceId 证据 id
     */
    private static void missing(String nodeId, String evidenceId) {
        Trace.at(TraceStage.FINALIZE, EVENT_TABLE_MISSING)
            .kv(KEY_NODE_ID, nodeId)
            .kv(KEY_EVIDENCE_ID, evidenceId)
            .info();
    }
}
