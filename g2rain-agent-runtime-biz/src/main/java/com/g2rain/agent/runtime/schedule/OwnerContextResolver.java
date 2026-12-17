package com.g2rain.agent.runtime.schedule;

import com.g2rain.agent.runtime.client.UserInternalClient;
import com.g2rain.agent.runtime.dao.po.ScheduleTaskPo;
import com.g2rain.agent.runtime.support.RuntimeUtils;
import com.g2rain.basis.enums.BasisErrorCode;
import com.g2rain.basis.vo.UserPrincipalVo;
import com.g2rain.common.exception.BusinessException;
import com.g2rain.common.exception.SystemErrorCode;
import com.g2rain.common.model.Result;
import com.g2rain.common.utils.Moments;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 用任务上的身份锚点向 Basis 复核创建者，组装本次执行使用的 {@link PrincipalContext}。
 * <p>
 * 调 Basis 时用后端上下文（不写 {@code applicationId}）；返回给执行的是带应用标识的创建者上下文。
 * </p>
 *
 * @author alpha
 * @since 2026/12/12
 */
@Component
@RequiredArgsConstructor
public class OwnerContextResolver {

    /**
     * Basis 受信身份查询。
     */
    private final UserInternalClient users;

    /**
     * 复核创建者并返回其上下文。
     * <p>
     * 通行证与任务锚点不一致，或 Basis 没有返回身份时，按用户不存在处理（身份失效）。
     * Basis 返回的业务异常原样抛出，由执行侧按错误类别决定是否暂停任务。
     * </p>
     *
     * @param task    任务行，含机构、用户、通行证、应用编码与语言锚点
     * @param traceId 本次执行的追踪号，后端调用与创建者上下文共用
     * @return 创建者上下文，已带应用标识与本次请求字段
     */
    public PrincipalContext resolve(ScheduleTaskPo task, String traceId) {
        // 同一次复核共用请求号和时间，便于把 Basis 调用和后面的对话对上
        String requestId = RuntimeUtils.uuid();
        String requestTime = Moments.format(Moments.now());
        PrincipalContext backend = backend(task.getAcceptLanguage(), traceId, requestId, requestTime);
        UserPrincipalVo vo = load(backend, task);
        // 没有身份，或通行证已不是创建时的那个，都视为身份失效
        if (Objects.isNull(vo) || !Objects.equals(vo.getPassportId(), task.getPassportId())) {
            throw new BusinessException(BasisErrorCode.USER_NOT_EXISTS_ILLEGAL);
        }
        return owner(vo, task.getAcceptLanguage(), traceId, requestId, requestTime);
    }

    /**
     * 按机构与用户组装身份上下文（媒体生成轮询等无通行证锚点的场景）。
     * <p>
     * 只写入机构、用户与本次请求字段，足够以该用户身份调 basis 入库；不走 Basis 受信复核。
     * </p>
     *
     * @param organId 机构 ID
     * @param userId  用户 ID
     * @param traceId 追踪号（沿用生成任务上的本轮 trace）
     * @return 带机构与用户的上下文
     */
    public PrincipalContext resolve(Long organId, Long userId, String traceId) {
        String requestId = RuntimeUtils.uuid();
        String requestTime = Moments.format(Moments.now());
        PrincipalContext ctx = PrincipalContext.of();
        ctx.setOrganId(organId);
        ctx.setUserId(userId);
        ctx.setTraceId(traceId);
        ctx.setRequestId(requestId);
        ctx.setRequestTime(requestTime);
        return ctx;
    }

    /**
     * 后端上下文：只放链路与语言锚点，不写 {@code applicationId}，{@code isBackEnd} 才为真。
     *
     * @param acceptLanguage 文案语言锚点；可空
     * @param traceId        追踪号
     * @param requestId      本次请求号
     * @param requestTime    本次请求时间文本
     * @return 未带应用标识的上下文
     */
    private static PrincipalContext backend(@Nullable String acceptLanguage, String traceId, String requestId,
                                            String requestTime) {
        PrincipalContext ctx = PrincipalContext.of();
        ctx.setTraceId(traceId); // 与执行记录同一条链路
        ctx.setRequestId(requestId); // 新的请求号，不复用用户当时的请求
        ctx.setRequestTime(requestTime); // 服务端当前时间
        ctx.setAcceptLanguage(acceptLanguage); // 文案语言随创建时的锚点
        return ctx;
    }

    /**
     * 在后端上下文里查询受信身份。下游失败由 Feign 解码成业务异常，原样抛出。
     *
     * @param backend 后端上下文
     * @param task    身份锚点来源
     * @return 身份数据；响应没有数据时为空
     */
    private @Nullable UserPrincipalVo load(PrincipalContext backend, ScheduleTaskPo task) {
        try {
            // 只有这个调用处在后端上下文里，调度线程本身没有用户上下文
            Result<UserPrincipalVo> result = PrincipalContextHolder.callWith(backend, () ->
                users.principal(task.getOrganId(), task.getUserId(), task.getApplicationId()));
            return Objects.isNull(result) ? null : result.getData();
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            // 调用没形成业务异常（超时、解码以外的故障）按内部错误交给执行侧，不当成身份失效
            throw new BusinessException(SystemErrorCode.SYSTEM_INTERNAL_ERROR, ex);
        }
    }

    /**
     * 创建者上下文：Basis 返回的身份字段，加上应用标识，以及与后端调用相同的请求字段。
     *
     * @param vo             受信身份
     * @param acceptLanguage 语言锚点；可空
     * @param traceId        追踪号
     * @param requestId      请求号
     * @param requestTime    请求时间文本
     * @return 带 {@code applicationId} 的创建者上下文
     */
    private static PrincipalContext owner(UserPrincipalVo vo, @Nullable String acceptLanguage, String traceId,
                                          String requestId, String requestTime) {
        PrincipalContext ctx = PrincipalContext.of();
        ctx.setClientId(vo.getClientId());
        ctx.setSessionType(vo.getSessionType());
        ctx.setPassportId(vo.getPassportId());
        ctx.setUserId(vo.getUserId());
        ctx.setMemberId(vo.getMemberId());
        ctx.setVisitorId(vo.getVisitorId());
        ctx.setName(vo.getName());
        ctx.setAdminUser(vo.isAdminUser());
        ctx.setOrganId(vo.getOrganId());
        ctx.setOrganName(vo.getOrganName());
        ctx.setOrganType(vo.getOrganType());
        ctx.setAdminCompany(vo.isAdminCompany());
        ctx.setDeptPath(vo.getDeptPath());
        ctx.setApplicationId(vo.getApplicationId()); // 带上应用后不再是后端调用
        ctx.setApplicationOrganId(vo.getApplicationOrganId());
        ctx.setTraceId(traceId); // 与 Basis 调用同一追踪号
        ctx.setRequestId(requestId);
        ctx.setRequestTime(requestTime);
        ctx.setAcceptLanguage(acceptLanguage);
        return ctx;
    }
}
