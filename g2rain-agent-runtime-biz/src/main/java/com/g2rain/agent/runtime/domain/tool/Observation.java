package com.g2rain.agent.runtime.domain.tool;


import com.g2rain.agent.runtime.enums.ModelHint;
import com.g2rain.agent.runtime.enums.RuntimeErrorCode;
import com.g2rain.common.utils.Strings;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

import java.util.List;

import java.util.Objects;

/**
 * 一次工具调用后的观测结果。
 *
 * <p>观测由产生方（工具调用、拦截器、内置工具）判定结论类型，并带上给模型的说明、业务载荷和错误码。
 * 非成功观测必须同时给出原因与下一步，{@link #message()} 统一拼成"原因。下一步：…"，模型据此决定后续动作。例如：
 * {@code Observation.success("查到订单", orderJson)}、
 * {@code Observation.rejected(RuntimeErrorCode.ARG_REJECTED, "缺少必填参数 [buyer]", "补齐后再调用")}，
 * 后者的说明为 {@code 缺少必填参数 [buyer]。下一步：补齐后再调用}。</p>
 *
 * @param outcome    结论类型
 * @param text       成功摘要，或非成功的原因
 * @param next       模型下一步；成功时为 {@code null}，非成功时必填
 * @param data       业务载荷；执行前被拦下时为 {@code null}
 * @param errorCode  错误码；成功时为 {@code null}，非成功时必填
 * @param reasonCode 扩展点原因编码（如 {@code Denial.code}）；可空
 * @param recap      记账摘要；工具没写时为 {@code null}
 * @author alpha
 * @since 2026/8/21
 */
public record Observation(Outcome outcome, String text, @Nullable String next, @Nullable JsonNode data,
                          @Nullable RuntimeErrorCode errorCode, @Nullable String reasonCode, @Nullable String recap) {

    /**
     * 追加警告时的换行。
     */
    private static final String LINE = "\n";

    /**
     * 非成功观测必须带错误码与下一步。
     */
    public Observation {
        if (outcome != Outcome.SUCCESS && (Objects.isNull(errorCode) || Strings.isBlank(next))) {
            throw new IllegalArgumentException("non-success observation requires errorCode and next step");
        }
    }

    /**
     * 工具执行成功。
     *
     * @param message 成功说明
     * @param data    业务载荷；可空
     * @return 成功观测
     */
    public static Observation success(String message, @Nullable JsonNode data) {
        return new Observation(Outcome.SUCCESS, message, null, data, null, null, null);
    }

    /**
     * 工具执行了但失败。
     *
     * @param errorCode 错误码
     * @param reason    失败原因
     * @param next      模型下一步
     * @return 失败观测
     */
    public static Observation failed(RuntimeErrorCode errorCode, String reason, String next) {
        return failed(errorCode, reason, next, null);
    }

    /**
     * 工具执行了但失败，保留响应体供证据与抽取使用。
     *
     * @param errorCode 错误码
     * @param reason    失败原因
     * @param next      模型下一步
     * @param data      响应体；可空
     * @return 失败观测
     */
    public static Observation failed(RuntimeErrorCode errorCode, String reason, String next, @Nullable JsonNode data) {
        return new Observation(Outcome.FAILED, reason, next, data, errorCode, null, null);
    }

    /**
     * 调用违反规则，执行前被拒。
     *
     * @param errorCode 错误码
     * @param reason    拒绝原因
     * @param next      模型下一步
     * @return 拒绝观测
     */
    public static Observation rejected(RuntimeErrorCode errorCode, String reason, String next) {
        return rejected(errorCode, reason, next, null);
    }

    /**
     * 调用违反规则，执行前被拒，并带扩展点原因编码。
     *
     * @param errorCode  错误码
     * @param reason     拒绝原因
     * @param next       模型下一步
     * @param reasonCode 扩展点原因编码；可空
     * @return 拒绝观测
     */
    public static Observation rejected(RuntimeErrorCode errorCode, String reason, String next,
                                       @Nullable String reasonCode) {
        return new Observation(Outcome.REJECTED, reason, next, null, errorCode, reasonCode, null);
    }

    /**
     * 调用正当，但须先完成前置步骤。
     *
     * @param errorCode 错误码
     * @param reason    推迟原因
     * @param next      须先完成的步骤
     * @return 推迟观测
     */
    public static Observation deferred(RuntimeErrorCode errorCode, String reason, String next) {
        return new Observation(Outcome.DEFERRED, reason, next, null, errorCode, null, null);
    }

    /**
     * 调用正当，但外部资源暂不可用。
     *
     * @param errorCode 错误码
     * @param reason    不可用原因
     * @param next      模型下一步
     * @return 资源不可用观测
     */
    public static Observation unavailable(RuntimeErrorCode errorCode, String reason, String next) {
        return new Observation(Outcome.UNAVAILABLE, reason, next, null, errorCode, null, null);
    }

    /**
     * 替换下一步，其余不变；用于外层按调用情形给出更具体的下一步。
     *
     * <p>例：已批准写操作执行失败时，把通用的"修正后再调用"换成"向用户说明并询问如何处理"。</p>
     *
     * @param next 新的下一步
     * @return 新观测
     */
    public Observation withNext(String next) {
        return new Observation(outcome, text, next, data, errorCode, reasonCode, recap);
    }

    /**
     * 在说明后追加警告，每条一行；用于附加检查放行但给出警告的调用。
     *
     * @param notices 警告文案
     * @return 新观测；没有警告时为本身
     */
    public Observation withNotices(List<String> notices) {
        if (notices.isEmpty()) {
            return this;
        }

        String appended = Strings.defaultIfBlank(text, "") + LINE + String.join(LINE, notices);
        return new Observation(outcome, appended, next, data, errorCode, reasonCode, recap);
    }

    /**
     * 带上工具写下的记账摘要。没有摘要时返回本身。
     *
     * @param recap 摘要；空白视为没有
     * @return 新观测，或本身
     */
    public Observation withRecap(@Nullable String recap) {
        if (Strings.isBlank(recap)) {
            return this;
        }
        return new Observation(outcome, text, next, data, errorCode, reasonCode, recap);
    }

    /**
     * 错误码编码。
     *
     * @return 错误码编码；没有错误码时为 {@code null}
     */
    public @Nullable String code() {
        RuntimeErrorCode code = errorCode;
        return Objects.isNull(code) ? null : code.code();
    }

    /**
     * 给模型的说明：成功时为摘要；非成功时为"原因。下一步：…"，原因末尾的标点去掉后再接下一步。
     *
     * <p>例：原因 {@code 缺少参数 [a]。}、下一步 {@code 补齐后再调用}，得到 {@code 缺少参数 [a]。下一步：补齐后再调用}。</p>
     *
     * @return 说明文案
     */
    public String message() {
        String step = next;
        if (Strings.isBlank(step)) {
            return text;
        }

        String head = Strings.defaultIfBlank(text, "").strip();
        String trailing = ModelHint.OBSERVATION_TRAILING.text();
        while (!head.isEmpty() && trailing.indexOf(head.charAt(head.length() - 1)) >= 0) {
            head = head.substring(0, head.length() - 1);
        }

        return ModelHint.OBSERVATION_WITH_NEXT.text("reason", head, "next", step.strip());
    }
}
