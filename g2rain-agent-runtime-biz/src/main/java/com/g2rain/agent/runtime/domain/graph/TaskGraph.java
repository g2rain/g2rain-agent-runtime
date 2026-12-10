package com.g2rain.agent.runtime.domain.graph;


import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.utils.Collections;
import com.g2rain.common.utils.Strings;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 一次任务的执行图：节点、依赖边及其调度查询规则的集合。
 * <p>
 * 能力概览：
 * <ul>
 *   <li>按节点 dependsOn 自动补边</li>
 *   <li>按 ID 查找、找挂起节点、唤醒焦点</li>
 *   <li>{@link #nextWave(String)}：算出本波可跑节点，本轮焦点优先（当前实现单节点调度）</li>
 *   <li>{@link #resumeAwaiting()}：只查询应回醒或链损坏的父节点，不改状态；升 READY / 失败由内核产出效果</li>
 * </ul>
 * 方法均同步或依赖可变列表，多线程场景需外部串行化访问。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Getter
@Setter
@NoArgsConstructor
public class TaskGraph {

    /**
     * 图上的全部节点；列表顺序用于稳定遍历，不等同于依赖拓扑顺序。
     */
    private List<TaskNode> nodes = new ArrayList<>();

    /**
     * 依赖边集合；调用 {@link #addNode(TaskNode)} 时按节点依赖自动补充。
     */
    private List<TaskEdge> edges = new ArrayList<>();

    /**
     * 加入一个节点，并按其 {@link TaskNode#getDependsOn()} 为每条依赖补一条边。
     * <p>边界：不校验 from 是否已存在；重复 add 同一节点会导致重复边。</p>
     *
     * @param node 待加入节点（须已设好 nodeId 与 dependsOn）
     */
    public synchronized void addNode(TaskNode node) {
        // 入图同时按 dependsOn 补边，调度只认边不回头改依赖列表
        nodes.add(node);
        node.getDependsOn().forEach(from -> edges.add(
            new TaskEdge(from, node.getNodeId())
        ));
    }

    /**
     * 增加一条普通依赖：{@code to} 依赖 {@code from}，并补一条边。
     *
     * <p>两端相同，或 {@code to} 不在图上、已经依赖 {@code from} 时不改。不改节点状态。</p>
     *
     * @param from 上游节点 id
     * @param to   下游节点 id
     */
    public synchronized void link(String from, String to) {
        if (from.equals(to)) {
            return;
        }

        TaskNode consumer = find(to);
        if (Objects.isNull(consumer) || consumer.getDependsOn().contains(from)) {
            return;
        }

        consumer.getDependsOn().add(from);
        edges.add(new TaskEdge(from, to));
    }

    /**
     * 节点是否为委派子节点：存在以它为起点的委派边。
     *
     * @param nodeId 节点 id
     * @return 是委派子节点时为 {@code true}
     */
    public boolean isDelegateChild(String nodeId) {
        return edges.stream().anyMatch(edge ->
            edge.isDelegate() && nodeId.equals(edge.getFrom())
        );
    }

    /**
     * 是否存在从子节点指向父节点的委派边。
     *
     * @param child  子节点 id
     * @param parent 父节点 id
     * @return 存在对应委派边时为 {@code true}
     */
    public boolean hasDelegateEdge(String child, String parent) {
        return edges.stream().anyMatch(edge ->
            edge.isDelegate() && child.equals(edge.getFrom()) && parent.equals(edge.getTo())
        );
    }

    /**
     * 是否已有对同一父节点、技能键和目标的委派，且该子节点已失败、取消或跳过。
     *
     * <p>同一技能已完成（{@link NodeStatus#DONE}）或仍在进行时不算重复。</p>
     *
     * @param parentId  父节点 id
     * @param skillKey  子步骤技能键；比较前去掉首尾空白
     * @param objective 子目标说明；可空
     * @return 已有失败、取消或跳过的同目标委派时为 {@code true}
     */
    public boolean delegatedBefore(String parentId, String skillKey, @Nullable String objective) {
        if (Collections.isEmpty(edges)) {
            return false;
        }

        String key = skillKey.trim();
        // 只认指向该父节点的委派边；子节点失败、取消或跳过才算重复，完成不算
        return edges.stream()
            .filter(edge -> edge.getType() == EdgeType.DELEGATE && parentId.equals(edge.getTo()))
            .map(edge -> find(edge.getFrom()))
            .filter(Objects::nonNull)
            .anyMatch(node -> key.equals(node.getSkillKey())
                && Objects.equals(objective, node.getObjective())
                && (node.getStatus() == NodeStatus.FAILED
                || node.getStatus() == NodeStatus.CANCELLED
                || node.getStatus() == NodeStatus.SKIPPED)
            );
    }

    /**
     * 建子节点并挂到父节点上：层级加一、加入图、父节点依赖子节点、补一条委派边。
     *
     * <p>子节点为新标识、技能键去空白、状态就绪、依赖为空。委派边从子节点指向父节点。本方法同步，避免并发委派丢边。</p>
     *
     * @param parentId  父节点 id，须已在图上
     * @param skillKey  子步骤技能键；写入前去掉首尾空白
     * @param objective 子目标说明；可空
     * @return 新建的子节点
     */
    public synchronized TaskNode delegate(String parentId, String skillKey, @Nullable String objective) {
        TaskNode parent = find(parentId);
        if (Objects.isNull(parent)) {
            // 父节点不在图上，无法确定层级和依赖
            throw new BusinessException(RuntimeErrorCode.DEPENDENCY_UNAVAILABLE, "parent");
        }

        // 新建就绪子节点：技能键去空白，层级为父节点加一，尚无依赖
        String childId = RuntimeUtils.uuid();
        TaskNode child = new TaskNode();
        child.setNodeId(childId);
        child.setSkillKey(skillKey.trim());
        child.setObjective(objective);
        child.setStatus(NodeStatus.READY);
        child.setDelegateDepth(parent.getDelegateDepth() + 1);
        child.setDependsOn(new ArrayList<>());
        addNode(child);

        // 父依赖子：子先跑。委派边从子节点指向父节点
        List<String> dependsOn = parent.getDependsOn();
        if (!dependsOn.contains(childId)) {
            dependsOn.add(childId);
            edges.add(new TaskEdge(childId, parent.getNodeId(), EdgeType.DELEGATE));
        }
        return child;
    }

    /**
     * 以该写工具为完成目标、尚未结束的其他节点。
     *
     * <p>规划把写操作分给了谁，就由谁执行；其他节点抢先调用会被写范围门拒绝。</p>
     *
     * @param toolName     写工具注册名
     * @param exceptNodeId 当前节点 ID，不计入
     * @return 第一个匹配节点；没有则 null
     */
    public @Nullable TaskNode targetOwner(String toolName, String exceptNodeId) {
        if (Collections.isEmpty(nodes)) {
            return null;
        }

        return nodes.stream()
            .filter(node -> !node.getNodeId().equals(exceptNodeId))
            .filter(node -> toolName.equals(node.getTarget()) && !node.getStatus().isTerminal())
            .findFirst()
            .orElse(null);
    }

    /**
     * 已完成的写步骤：DONE 且有完成目标的节点标题（空则目标说明），按图中顺序。
     *
     * <p>有完成目标的节点须目标写操作成功才能 DONE，因此这些节点都已完成一次写入。</p>
     *
     * @return 步骤名称；没有为空列表
     */
    public List<String> doneWriteSteps() {
        List<String> steps = new ArrayList<>();
        for (TaskNode node : nodes) {
            if (node.getStatus() != NodeStatus.DONE || Strings.isBlank(node.getTarget())) {
                continue;
            }
            String title = node.getTitle();
            String step = Strings.isNotBlank(title) ? title : node.getObjective();
            if (Objects.nonNull(step) && Strings.isNotBlank(step)) {
                steps.add(step);
            }
        }
        return steps;
    }

    /**
     * 按节点 ID 查找。
     *
     * @param nodeId 节点 ID；空白则直接返回 null
     * @return 第一个匹配节点；图空或不存在则 null
     */
    public @Nullable TaskNode find(String nodeId) {
        // 空白 ID 无法定位
        if (Strings.isBlank(nodeId)) {
            return null;
        }

        if (Collections.isEmpty(nodes)) {
            return null;
        }

        return nodes.stream().filter(node ->
            nodeId.equals(node.getNodeId())
        ).findFirst().orElse(null);
    }

    /**
     * 查看（不改状态）当前应关注的挂起节点。
     * <p>
     * focusNodeId 非空：只认「ID 匹配且仍 SUSPENDED」的那一个；
     * focusNodeId 空白：退回 {@link #findSuspended()} 找图上第一个挂起节点。
     * </p>
     *
     * @param focusNodeId 期望的焦点节点 ID，可为 null/空白
     * @return 匹配的挂起节点；找不到则 null
     */
    public @Nullable TaskNode peekSuspendedFocus(@Nullable String focusNodeId) {
        // 空图没有挂起焦点，避免对流空集合
        if (Collections.isEmpty(nodes)) {
            return null;
        }

        // 未指定焦点：退回图上第一个 SUSPENDED
        if (Strings.isBlank(focusNodeId)) {
            return findSuspended();
        }

        // 指定焦点：ID 匹配且仍为 SUSPENDED 才算
        return nodes.stream()
            .filter(o -> focusNodeId.equals(o.getNodeId()))
            .filter(o -> o.getStatus().isSuspended())
            .findFirst()
            .orElse(null);
    }

    /**
     * 找图上第一个状态为 SUSPENDED 的节点。
     *
     * @return 挂起节点；图空或没有挂起则 null
     */
    public @Nullable TaskNode findSuspended() {
        if (Collections.isEmpty(nodes)) {
            return null;
        }

        return nodes.stream().filter(node ->
            node.getStatus().isSuspended()
        ).findFirst().orElse(null);
    }

    /**
     * 把指定焦点节点从挂起改为 READY，并返回该节点。
     * <p>
     * 仅当 ID 匹配且当前仍是 SUSPENDED 时生效；已非挂起则跳过继续找。
     * 边界：focusNodeId 空白、图空、找不到匹配挂起节点 → 返回 null，不改任何状态。
     * </p>
     *
     * @param focusNodeId 要唤醒的节点 ID
     * @return 被改为 READY 的节点；未改动则 null
     */
    public @Nullable TaskNode focusSuspended(@Nullable String focusNodeId) {
        // 空白焦点 ID 无法唤醒
        if (Strings.isBlank(focusNodeId)) {
            return null;
        }

        if (Collections.isEmpty(nodes)) {
            return null;
        }

        // 遍历找匹配的挂起节点
        for (TaskNode node : nodes) {
            // ID 对不上就跳过
            if (!focusNodeId.equals(node.getNodeId())) {
                continue;
            }

            // 已经不是挂起，不能当焦点唤醒
            if (!node.getStatus().isSuspended()) {
                continue;
            }

            // SUSPENDED → READY，本轮可继续调度
            node.setStatus(NodeStatus.READY);
            return node;
        }

        // 没命中任何可唤醒节点
        return null;
    }

    /**
     * 与 {@link #focusSuspended} 相同的就绪逻辑，但不返回节点（仅副作用）。
     * <p>focusNodeId 空白或未命中挂起节点时静默返回。</p>
     *
     * @param focusNodeId 要置为 READY 的挂起节点 ID
     */
    public void readySuspendedFocus(@Nullable String focusNodeId) {
        focusSuspended(focusNodeId);
    }

    /**
     * 计算下一波可执行节点，不改任何节点状态。
     * <p>
     * 步骤：收集已 unlocksDownstream 的节点 ID；焦点节点排在最前，其余按列表顺序遍历，
     * 跳过不可调度的，依赖未齐的也跳过；依赖齐的节点（含仍为 PENDING 的）加入波。
     * 委派回醒由调用方先执行 {@link #resumeAwaiting()}，升 READY 由图内核效果完成。
     * 当前实现在加入第一个节点后 break（单节点调度）；要同级并行时去掉该 break。
     * 焦点优先保证本轮唤醒的节点（确认审批、回答追问）先执行，而不是被列表中靠前的其他节点抢先。
     * </p>
     *
     * @param focusNodeId 本轮焦点节点 ID；可空
     * @return 本波节点列表；图空则为空列表（不可变）
     */
    public List<TaskNode> nextWave(@Nullable String focusNodeId) {
        if (Collections.isEmpty(this.nodes)) {
            return List.of();
        }

        // 已完成或跳过的节点，视为下游依赖已满足
        Set<String> completed = nodes.stream()
            .filter(o -> o.getStatus().unlocksDownstream())
            .map(TaskNode::getNodeId)
            .collect(Collectors.toSet());

        // 收集本波可跑节点
        List<TaskNode> wave = new ArrayList<>();
        for (TaskNode node : focusFirst(focusNodeId)) {
            NodeStatus status = node.getStatus();
            // RUNNING / SUSPENDED / 终态等一律不入波
            if (!status.isSchedulable()) {
                continue;
            }

            // 还有上游没放开，继续等
            if (!dependencySatisfied(node, completed)) {
                continue;
            }

            // 依赖齐了即入波；PENDING 升 READY 由图内核效果完成
            wave.add(node);

            /*
             * 单节点调度
             * 要同级并行时去掉此 break
             */
            break;
        }

        // 交出本波列表（可能空）
        return wave;
    }

    /**
     * 取波遍历顺序：焦点节点在前，其余保持列表顺序。
     *
     * @param focusNodeId 本轮焦点节点 ID；可空或不在图中时直接返回原列表
     * @return 遍历顺序
     */
    private List<TaskNode> focusFirst(@Nullable String focusNodeId) {
        TaskNode focus = Strings.isBlank(focusNodeId) ? null : find(focusNodeId);
        if (Objects.isNull(focus)) {
            return nodes;
        }

        List<TaskNode> ordered = new ArrayList<>(nodes.size());
        ordered.add(focus);
        nodes.stream().filter(node -> node != focus).forEach(ordered::add);
        return ordered;
    }

    /**
     * 判断节点的所有依赖是否已经满足。
     *
     * <p>普通依赖要求出现在本轮已完成集合中；委派依赖则要求子节点已经进入终态。</p>
     *
     * @param node      待判断节点
     * @param completed 本轮已完成的普通依赖节点 id
     * @return 所有依赖都满足时返回 {@code true}
     */
    private boolean dependencySatisfied(TaskNode node, Set<String> completed) {
        for (String depId : node.getDependsOn()) {
            if (delegateUpstream(node.getNodeId(), depId)) {
                TaskNode dep = find(depId);
                if (Objects.isNull(dep) || !dep.getStatus().isTerminal()) {
                    return false;
                }
            } else if (!completed.contains(depId)) {
                return false;
            }
        }

        return true;
    }

    /**
     * 判断指定依赖是否通过委派边连接到当前节点。
     *
     * @param nodeId 当前节点 id
     * @param depId  依赖节点 id
     * @return 存在对应 DELEGATE 边时返回 {@code true}
     */
    private boolean delegateUpstream(String nodeId, String depId) {
        return edges.stream().anyMatch(o ->
            o.isDelegate() && depId.equals(o.getFrom()) && nodeId.equals(o.getTo())
        );
    }

    /**
     * 扫描 WAITING_DELEGATE 发起节点，只查询、不改状态。
     * <p>
     * {@link DelegateScan#wake()} 为子节点均已终态的父节点；{@link DelegateScan#broken()} 为没有子节点或子节点缺失的父节点。
     * 前置 FAILED / CANCELLED / SKIPPED 不连锁失败，只记入 wake（升 READY 由图内核效果完成）。
     * </p>
     *
     * @return 应回醒与链损坏的父节点 id
     */
    public DelegateScan resumeAwaiting() {
        if (Collections.isEmpty(nodes)) {
            return new DelegateScan(List.of(), List.of());
        }

        List<String> wake = new ArrayList<>();
        List<String> broken = new ArrayList<>();
        for (TaskNode parent : nodes) {
            // 只看等委派的发起节点
            if (parent.getStatus() != NodeStatus.WAITING_DELEGATE) {
                continue;
            }

            List<String> childIds = edges.stream()
                .filter(TaskEdge::isDelegate)
                .filter(edge -> parent.getNodeId().equals(edge.getTo()))
                .map(TaskEdge::getFrom)
                .toList();
            // 没有子节点，或委派边指向缺失节点：链已坏，本方法不改状态
            if (Collections.isEmpty(childIds) || childIds.stream().anyMatch(id -> Objects.isNull(find(id)))) {
                broken.add(parent.getNodeId());
                continue;
            }

            boolean childStillOpen = childIds.stream()
                .map(this::find)
                .anyMatch(child -> Objects.nonNull(child) && !child.getStatus().isTerminal());
            if (!childStillOpen) {
                // 子节点均终态：记入 wake，FAILED 子节点不连锁失败
                wake.add(parent.getNodeId());
            }
        }
        return new DelegateScan(List.copyOf(wake), List.copyOf(broken));
    }

    /**
     * 委派回醒扫描结果：应升 READY 的父节点，以及链已损坏的父节点。
     *
     * @param wake   子节点都已终态、应回醒的父节点 id
     * @param broken 没有子节点或子节点缺失的父节点 id
     * @author alpha
     * @since 2026/12/10
     */
    public record DelegateScan(List<String> wake, List<String> broken) {
    }

    /**
     * 沿依赖边（含委派）向上追溯的全部上游节点，近的在前。
     *
     * @param nodeId 当前节点 id
     * @return 上游节点 id；没有为空列表
     */
    public List<String> upstream(String nodeId) {
        List<String> found = new ArrayList<>();
        Set<String> seen = new HashSet<>(Set.of(nodeId));
        Deque<String> queue = new ArrayDeque<>(List.of(nodeId));
        while (!queue.isEmpty()) {
            String current = queue.poll();
            edges.stream()
                .filter(edge -> current.equals(edge.getTo()))
                .map(TaskEdge::getFrom)
                .filter(seen::add)
                .forEach(from -> {
                    found.add(from);
                    queue.add(from);
                });
        }
        return found;
    }
}
