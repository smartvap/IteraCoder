package com.agenthub.ai.rcagent.engine.support;

import com.agenthub.ai.base.context.BaseContext;
import com.agenthub.ai.rcagent.engine.config.RcaRbacProperties;
import org.springframework.stereotype.Component;

/**
 * 审核权限判定（唯一入口）：谁能看审核原文、谁能做审核决策。
 *
 * <p>未启用校验时一律放行（占位鉴权阶段，零回归）；启用后按用户 ID 白名单判定，
 * 白名单为空即 fail-closed。</p>
 */
@Component
public class RcaReviewPermission {

    private final RcaRbacProperties properties;

    public RcaReviewPermission(RcaRbacProperties properties) {
        this.properties = properties;
    }

    /** 当前用户是否具备审核权限 */
    public boolean canReview() {
        if (!properties.isEnabled()) {
            return true;
        }
        Long userId = BaseContext.getCurrentId();
        return userId != null && properties.getReviewerUserIds() != null
                && properties.getReviewerUserIds().contains(userId);
    }
}
