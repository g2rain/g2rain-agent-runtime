package com.g2rain.agent.runtime.support;


import com.g2rain.common.json.JsonCodec;
import com.g2rain.common.json.JsonCodecFactory;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 保结构裁剪 JSON：超出上限时先截短最长的字符串叶子，仍超长再折叠最大的对象或数组，输出始终是合法 JSON。
 *
 * <p>长文本（正文、描述）先被截短，键名与 id、名称、状态这类短字段尽量原样保留。不改调用方传入的节点。</p>
 *
 * <pre>{@code
 * String text = JsonClip.of(payload, 8000);
 * }</pre>
 *
 * @author alpha
 * @since 2026/11/16
 */
public final class JsonClip {

    /**
     * 序列化与按路径改写节点。
     */
    private static final JsonCodec JSON = JsonCodecFactory.instance();

    /**
     * 包装键：把任意根节点放进对象里统一按路径改写，输出时再取出。
     */
    private static final String HOLDER = "v";

    /**
     * 截短字符串叶子的最多轮数。
     */
    private static final int SHRINK_ROUNDS = 64;

    /**
     * 折叠容器的最多轮数。
     */
    private static final int COLLAPSE_ROUNDS = 32;

    /**
     * 静态工具，禁止实例化。
     */
    private JsonClip() {

    }

    /**
     * 不超过上限时原样序列化；超出则保结构裁剪。
     *
     * @param node     待裁剪节点
     * @param maxChars 序列化长度上限；小于 1 时按 1 处理
     * @return 合法 JSON；对象根折叠到底为 {@code {}}，数组根为 {@code []}
     */
    public static String of(JsonNode node, int maxChars) {
        int max = Math.max(1, maxChars);
        String json = JSON.obj2str(node);
        if (json.length() <= max) {
            return json;
        }

        ObjectNode holder = JsonNodeFactory.instance.objectNode();
        holder.set(HOLDER, node.deepCopy());
        // 包装对象比原值多出 {"v":} 这几个字符，上限同步放宽
        int holderLen = JSON.obj2str(holder).length();
        int budget = max + holderLen - json.length();
        Clip clip = collect(holder, holderLen);
        shrinkStringLeaves(holder, budget, clip);
        collapseToFit(holder, budget, clip);
        String clipped = JSON.obj2str(holder.get(HOLDER));
        if (clipped.length() <= max) {
            return clipped;
        }

        return node.isArray() ? "[]" : "{}";
    }

    /**
     * 保留键名，把最长的字符串叶子逐步截短，直到序列化长度不超过上限。
     * 长度按收集时记下的编码长度做差，不再每轮整树序列化。
     *
     * @param root 就地修改的包装对象
     * @param max  序列化长度上限
     * @param clip 已收集的叶子、容器与当前长度
     */
    private static void shrinkStringLeaves(ObjectNode root, int max, Clip clip) {
        for (int guard = 0; guard < SHRINK_ROUNDS && clip.length > max; guard++) {
            StringLeaf longest = longestLeaf(clip.leaves);
            // 没有可截的非空字符串则停，避免空转
            if (Objects.isNull(longest)) {
                return;
            }

            int excess = clip.length - max;
            int keep = Math.max(0, longest.value.length() - excess - 1);
            String next = keep == 0 ? "" : longest.value.substring(0, keep);
            JsonNode node = JsonNodeFactory.instance.stringNode(next);
            int after = JSON.obj2str(node).length();
            setAt(root, longest.path, node);
            int delta = longest.encoded - after;
            longest.value = next;
            longest.encoded = after;
            applyDelta(clip, longest.path, delta);
        }
    }

    /**
     * 仍超长时把序列化最长的非根容器收成空对象或空数组，保证合法 JSON。
     *
     * @param root 就地修改的包装对象
     * @param max  序列化长度上限
     * @param clip 已收集的叶子、容器与当前长度
     */
    private static void collapseToFit(ObjectNode root, int max, Clip clip) {
        for (int guard = 0; guard < COLLAPSE_ROUNDS && clip.length > max; guard++) {
            Container biggest = biggestContainer(clip.containers);
            // 没有可折叠容器则停，交由调用方兜底
            if (Objects.isNull(biggest)) {
                return;
            }

            JsonNode empty = biggest.array
                ? JsonNodeFactory.instance.arrayNode()
                : JsonNodeFactory.instance.objectNode();
            setAt(root, biggest.path, empty);
            int delta = biggest.length - JSON.obj2str(empty).length();
            applyDelta(clip, biggest.path, delta);
            biggest.collapsed = true;
            // 父容器已清空，子路径再写会把结构造回来
            for (Container container : clip.containers) {
                if (contains(biggest.path, container.path)) {
                    container.collapsed = true;
                }
            }
            for (StringLeaf leaf : clip.leaves) {
                if (contains(biggest.path, leaf.path)) {
                    leaf.dead = true;
                }
            }
        }
    }

    /**
     * 一次走完字符串叶子和非根非空容器，并记下各自的序列化长度。
     *
     * @param root   包装对象
     * @param length 包装对象当前序列化长度
     * @return 后续截短、折叠共用的快照
     */
    private static Clip collect(JsonNode root, int length) {
        List<StringLeaf> leaves = new ArrayList<>();
        List<Container> containers = new ArrayList<>();
        JSON.walk(root, JsonCodec.Order.DEPTH_FIRST, (path, node, _) -> {
            if (node.isString()) {
                leaves.add(new StringLeaf(path, node.asString(), JSON.obj2str(node).length()));
            } else if (Strings.isNotBlank(path) && node.isContainer() && !node.isEmpty()) {
                containers.add(new Container(path, JSON.obj2str(node).length(), node.isArray()));
            }
            return JsonCodec.Visit.CONTINUE;
        });
        return new Clip(length, leaves, containers);
    }

    /**
     * 取第一个最长的非空字符串叶子。长度相同保留先遇到的，与原先稳定排序一致。
     *
     * @param leaves 字符串叶子
     * @return 可截短的叶子；没有时为 {@code null}
     */
    private static @Nullable StringLeaf longestLeaf(List<StringLeaf> leaves) {
        StringLeaf longest = null;
        for (StringLeaf leaf : leaves) {
            if (leaf.dead || leaf.value.isEmpty()) {
                continue;
            }
            if (Objects.isNull(longest) || leaf.value.length() > longest.value.length()) {
                longest = leaf;
            }
        }
        return longest;
    }

    /**
     * 取第一个序列化最长的未折叠容器。长度相同保留先遇到的。
     *
     * @param containers 容器
     * @return 可折叠的容器；没有时为 {@code null}
     */
    private static @Nullable Container biggestContainer(List<Container> containers) {
        Container biggest = null;
        for (Container container : containers) {
            if (container.collapsed) {
                continue;
            }
            if (Objects.isNull(biggest) || container.length > biggest.length) {
                biggest = container;
            }
        }
        return biggest;
    }

    /**
     * 从当前总长度和包含该路径的容器上减去编码长度差。
     *
     * @param clip  快照
     * @param path  被改写的路径
     * @param delta 序列化减少的字符数
     */
    private static void applyDelta(Clip clip, String path, int delta) {
        clip.length -= delta;
        for (Container container : clip.containers) {
            if (container.collapsed) {
                continue;
            }
            if (container.path.equals(path) || contains(container.path, path)) {
                container.length -= delta;
            }
        }
    }

    /**
     * 判断子路径是否落在容器路径之下。
     *
     * @param parent 容器路径
     * @param child  子路径
     * @return 子路径以容器路径加 {@code .} 或 {@code [} 开头时为真
     */
    private static boolean contains(String parent, String child) {
        if (!child.startsWith(parent) || child.length() == parent.length()) {
            return false;
        }
        char next = child.charAt(parent.length());
        return next == '.' || next == '[';
    }

    /**
     * 按路径覆盖节点；空路径不写，避免把整棵树换成标量。
     *
     * @param root  对象根
     * @param path  点/下标路径
     * @param value 新值
     */
    private static void setAt(ObjectNode root, String path, JsonNode value) {
        // 空路径不覆盖根，避免把整棵树换成标量后无法再当对象摘要
        if (Strings.isBlank(path)) {
            return;
        }

        JSON.upsertNode(root, path, value, true);
    }

    /**
     * 一次收集的叶子、容器和当前序列化长度。
     */
    private static final class Clip {

        private int length;

        private final List<StringLeaf> leaves;

        private final List<Container> containers;

        private Clip(int length, List<StringLeaf> leaves, List<Container> containers) {
            this.length = length;
            this.leaves = leaves;
            this.containers = containers;
        }
    }

    /**
     * 字符串叶子：路径、当前文本和带引号的编码长度。
     */
    private static final class StringLeaf {

        private final String path;

        private String value;

        private int encoded;

        private boolean dead;

        private StringLeaf(String path, String value, int encoded) {
            this.path = path;
            this.value = value;
            this.encoded = encoded;
        }
    }

    /**
     * 可折叠容器：路径、当前序列化长度、是否数组。
     */
    private static final class Container {

        private final String path;

        private int length;

        private final boolean array;

        private boolean collapsed;

        private Container(String path, int length, boolean array) {
            this.path = path;
            this.length = length;
            this.array = array;
        }
    }
}
