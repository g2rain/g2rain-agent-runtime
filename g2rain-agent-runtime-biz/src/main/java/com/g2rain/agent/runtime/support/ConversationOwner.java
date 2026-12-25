package com.g2rain.agent.runtime.support;

import com.g2rain.common.enums.SessionType;
import com.g2rain.common.utils.Strings;
import com.g2rain.common.web.PrincipalContextHolder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 当前请求可访问会话的属主范围。
 *
 * <p>属主可以是员工用户或会员：会员会话主属主取 {@code memberId}，其余取 {@code userId}；
 * 二者与访客 ID 共用同一取号来源，可直接写入现有 {@code user_id} 列。</p>
 *
 * @author alpha
 * @since 2026/11/26
 */
@SuppressWarnings("ClassCanBeRecord")
public final class ConversationOwner {

    private final @Nullable Long organId;

    private final @Nullable Long ownerId;

    private final List<Long> ownerIds;

    /**
     * @param organId   当前机构
     * @param ownerId   当前主属主（员工为 userId，会员为 memberId）
     * @param visitorId 当前访客
     */
    private ConversationOwner(@Nullable Long organId, @Nullable Long ownerId, @Nullable Long visitorId) {
        this.organId = organId;
        this.ownerId = ownerId;
        List<Long> ids = new ArrayList<>();
        if (Objects.nonNull(ownerId)) {
            ids.add(ownerId);
        }
        if (Objects.nonNull(visitorId) && !Objects.equals(visitorId, ownerId)) {
            ids.add(visitorId);
        }
        this.ownerIds = List.copyOf(ids);
    }

    /**
     * 从当前主体上下文构建会话属主范围。
     *
     * @return 当前机构及可访问会话的属主范围
     */
    public static ConversationOwner current() {
        Long ownerId = SessionType.isMember(PrincipalContextHolder.getSessionType())
            ? PrincipalContextHolder.getMemberId()
            : PrincipalContextHolder.getUserId();
        return new ConversationOwner(
            PrincipalContextHolder.getOrganId(),
            ownerId,
            PrincipalContextHolder.getVisitorId()
        );
    }

    /**
     * 返回当前机构。
     *
     * @return 当前机构；未认证时为空
     */
    public @Nullable Long organId() {
        return organId;
    }

    /**
     * 返回当前主属主。
     *
     * @return 员工为 userId，会员为 memberId；未认证时为空
     */
    public @Nullable Long ownerId() {
        return ownerId;
    }

    /**
     * 返回当前请求可访问会话的属主 ID。
     *
     * @return 主属主 ID 和可选的访客 ID
     */
    public List<Long> ownerIds() {
        return ownerIds;
    }

    /**
     * 判断给定的会话属主是否属于当前请求。
     *
     * @param rowOwnerId 会话记录或热态中的属主 ID
     * @return 属主属于当前主属主或访客时为 {@code true}
     */
    public boolean owns(@Nullable Long rowOwnerId) {
        return Objects.nonNull(rowOwnerId) && ownerIds.contains(rowOwnerId);
    }

    /**
     * 判断热态中的字符串属主是否属于当前请求。
     *
     * @param rowOwnerId 热态栅栏中的属主 ID
     * @return 属主属于当前主属主或访客时为 {@code true}
     */
    public boolean owns(@Nullable String rowOwnerId) {
        if (Strings.isBlank(rowOwnerId)) {
            return false;
        }
        try {
            return owns(Long.valueOf(rowOwnerId));
        } catch (NumberFormatException exception) {
            return false;
        }
    }
}
