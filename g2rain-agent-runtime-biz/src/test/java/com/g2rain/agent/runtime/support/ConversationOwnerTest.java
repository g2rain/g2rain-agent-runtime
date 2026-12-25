package com.g2rain.agent.runtime.support;

import com.g2rain.common.enums.SessionType;
import com.g2rain.common.web.PrincipalContext;
import com.g2rain.common.web.PrincipalContextHolder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConversationOwner} 员工 / 访客 / 会员属主范围。
 *
 * @author alpha
 * @since 2026/12/24
 */
class ConversationOwnerTest {

    @Test
    void employeeOwnerUsesUserIdAndOptionalVisitor() {
        PrincipalContext context = PrincipalContext.of();
        context.setSessionType(SessionType.USER);
        context.setOrganId(1L);
        context.setUserId(10L);
        context.setVisitorId(20L);

        AtomicReference<ConversationOwner> ref = new AtomicReference<>();
        PrincipalContextHolder.runWith(context, () -> ref.set(ConversationOwner.current()));

        ConversationOwner owner = ref.get();
        assertEquals(1L, owner.organId());
        assertEquals(10L, owner.ownerId());
        assertEquals(List.of(10L, 20L), owner.ownerIds());
        assertTrue(owner.owns(10L));
        assertTrue(owner.owns(20L));
        assertFalse(owner.owns(99L));
    }

    @Test
    void visitorOnlyMergesWhenDifferentFromOwner() {
        PrincipalContext context = PrincipalContext.of();
        context.setSessionType(SessionType.USER);
        context.setOrganId(1L);
        context.setUserId(10L);
        context.setVisitorId(10L);

        AtomicReference<ConversationOwner> ref = new AtomicReference<>();
        PrincipalContextHolder.runWith(context, () -> ref.set(ConversationOwner.current()));

        assertEquals(List.of(10L), ref.get().ownerIds());
    }

    @Test
    void anonymousVisitorUsesUserIdAsOwner() {
        PrincipalContext context = PrincipalContext.of();
        context.setSessionType(SessionType.ANONYMOUS);
        context.setOrganId(1L);
        context.setUserId(20L);

        AtomicReference<ConversationOwner> ref = new AtomicReference<>();
        PrincipalContextHolder.runWith(context, () -> ref.set(ConversationOwner.current()));

        ConversationOwner owner = ref.get();
        assertEquals(1L, owner.organId());
        assertEquals(20L, owner.ownerId());
        assertEquals(List.of(20L), owner.ownerIds());
        assertTrue(owner.owns(20L));
        assertFalse(owner.owns(99L));
    }

    @Test
    void memberOwnerUsesMemberIdAndCannotOwnOthers() {
        PrincipalContext context = PrincipalContext.of();
        context.setSessionType(SessionType.MEMBER);
        context.setOrganId(1L);
        context.setMemberId(88L);
        context.setUserId(10L);

        AtomicReference<ConversationOwner> ref = new AtomicReference<>();
        PrincipalContextHolder.runWith(context, () -> ref.set(ConversationOwner.current()));

        ConversationOwner owner = ref.get();
        assertEquals(88L, owner.ownerId());
        assertEquals(List.of(88L), owner.ownerIds());
        assertTrue(owner.owns(88L));
        assertFalse(owner.owns(10L));
        assertFalse(owner.owns(99L));
    }
}
