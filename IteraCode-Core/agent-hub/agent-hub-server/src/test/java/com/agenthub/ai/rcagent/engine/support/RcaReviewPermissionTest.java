package com.agenthub.ai.rcagent.engine.support;

import com.agenthub.ai.base.context.BaseContext;
import com.agenthub.ai.rcagent.engine.config.RcaRbacProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审核权限判定：未启用放行；启用后按白名单，空白名单 fail-closed。
 */
class RcaReviewPermissionTest {

    private static RcaReviewPermission permission(boolean enabled, List<Long> reviewers) {
        RcaRbacProperties properties = new RcaRbacProperties();
        properties.setEnabled(enabled);
        properties.setReviewerUserIds(reviewers);
        return new RcaReviewPermission(properties);
    }

    @AfterEach
    void clear() {
        BaseContext.removeCurrentId();
    }

    @Test
    @DisplayName("未启用校验 → 一律放行（占位鉴权阶段零回归）")
    void shouldAllowWhenDisabled() {
        BaseContext.setCurrentId(1L);
        assertTrue(permission(false, List.of()).canReview());
    }

    @Test
    @DisplayName("启用后仅白名单用户可审核")
    void shouldCheckWhitelistWhenEnabled() {
        BaseContext.setCurrentId(1522022L);
        assertTrue(permission(true, List.of(1522022L)).canReview());

        BaseContext.setCurrentId(7L);
        assertFalse(permission(true, List.of(1522022L)).canReview());
    }

    @Test
    @DisplayName("启用但白名单为空 / 无登录用户 → fail-closed")
    void shouldFailClosed() {
        BaseContext.setCurrentId(1522022L);
        assertFalse(permission(true, List.of()).canReview());

        BaseContext.removeCurrentId();
        assertFalse(permission(true, List.of(1522022L)).canReview());
    }
}
