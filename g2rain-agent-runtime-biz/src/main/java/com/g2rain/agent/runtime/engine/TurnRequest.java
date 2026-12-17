package com.g2rain.agent.runtime.engine;


import com.g2rain.agent.runtime.domain.state.task.ResumeAction;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * 进入会话编排入口的一次用户请求。
 * <p>
 * 经 {@code POST /v1/chat/completions} 等入口传入：标明渠道、可选指定 Agent / 会话，
 * 以及本轮用户原文或挂起恢复动作。活跃任务以会话栅栏 {@code activeTaskId} 为准，请求不带 taskId。
 * </p>
 * <p>
 * 例：首聊只带 {@code channel} + {@code userInput}，服务端生成 conversationId；
 * 续聊带上已有 conversationId；从挂起恢复时可带 {@code action=CONFIRM} 与补充 {@code userInput}。
 * </p>
 *
 * @author alpha
 * @since 2026/8/21
 */
@Getter
@Setter
@NoArgsConstructor
@Schema(description = "本轮请求：渠道、会话/任务定位、用户输入与挂起恢复动作")
public final class TurnRequest {

    /**
     * 请求渠道标识。
     * <p>用于区分来源端，例：{@code web}。</p>
     */
    @NotBlank
    @Schema(description = "请求渠道标识", example = "web", requiredMode = Schema.RequiredMode.REQUIRED)
    private String channel;

    /**
     * 显式指定的 Agent 主键。
     * <p>为空时由路由/意图决策选定 Agent；非空时可强制绑定或参与换 Agent 判定。</p>
     */
    @Nullable
    @Schema(description = "显式指定的 Agent 主键；为空则由路由决策", example = "1001")
    private Long agentId;

    /**
     * 指定只跑这一个技能，用于调试；须同时给 {@link #agentId}，仅开新任务时生效。
     */
    @Nullable
    @Size(max = 128)
    @Schema(description = "指定只跑这一个技能，用于调试；须同时给 agentId，仅开新任务时生效", example = "cms.article.lifecycle")
    private String skillKey;

    /**
     * 指定某个技能按某条修订运行，用于验证尚未发布的修订；须同时给 {@link #agentId}，仅开新任务时生效。
     */
    @Nullable
    @Schema(description = "指定某个技能按某条修订运行，用于验证尚未发布的修订；须同时给 agentId，仅开新任务时生效", example = "9001")
    private Long skillRevisionId;

    /**
     * 本轮选用的模型名；为空时由模型服务按默认路由。
     */
    @Nullable
    @Schema(description = "本轮选用的模型名；为空时由模型服务按默认路由", example = "qwen3-32b")
    private String model;

    /**
     * 用户时区（IANA，如 {@code Asia/Shanghai}）。
     * <p>缺失或不合法时按服务端缺省时区计算「今天」和历史日期边界。</p>
     */
    @Nullable
    @Schema(description = "用户时区 IANA 名，如 Asia/Shanghai；不传按服务端缺省时区", example = "Asia/Shanghai")
    private String timeZone;

    /**
     * 会话 ID。
     * <p>为空表示新会话，服务端会生成并落会话骨架；续聊/恢复时传入已有 id，不存在或不属于当前用户时拒绝。</p>
     */
    @Schema(description = "会话 ID；为空表示新建会话，非空须为当前用户已有会话", example = "abc")
    private String conversationId;

    /**
     * 本轮用户原文输入。
     * <p>新开任务或追问回复时填写；纯确认/拒绝等动作场景可为空。</p>
     */
    @Nullable
    @Schema(description = "本轮用户原文；追问回复或新开任务时填写", example = "帮我查一下订单 ORD-10086 的物流")
    private String userInput;

    /**
     * 本轮用户附件的文件库 ID 列表；图片或视频，先经 basis 上传。
     */
    @Nullable
    @Schema(description = "本轮用户附件文件 ID 列表；图片或视频", example = "[1001, 1002]")
    private List<Long> fileIds;

    /**
     * 新会话的标题；为空取用户输入。
     */
    @Nullable
    @Schema(description = "新会话的标题；为空取用户输入", example = "定时 · 日报 · 2026-12-12")
    private String title;

    /**
     * 挂起恢复动作；为空表示本轮不是结构化恢复请求。
     * <p>
     * 节点挂起后用户选择如何继续：{@link ResumeAction#REPLY} 文字回复、
     * {@link ResumeAction#CONFIRM} 确认、{@link ResumeAction#REJECT} 拒绝、
     * {@link ResumeAction#CANCEL} 取消。非恢复场景为 {@code null}。
     * </p>
     */
    @Nullable
    @Schema(description = "挂起恢复动作：REPLY / CONFIRM / REJECT / CANCEL；非恢复场景为空", example = "REPLY", allowableValues = {"REPLY", "CONFIRM", "REJECT", "CANCEL"})
    private ResumeAction action;
}
