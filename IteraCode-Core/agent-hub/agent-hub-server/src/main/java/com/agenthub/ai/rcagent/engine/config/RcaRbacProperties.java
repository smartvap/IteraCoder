package com.agenthub.ai.rcagent.engine.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * RCAgent 审核权限配置（占位鉴权阶段的 RBAC 轻量版）。
 *
 * <p>{@code enabled=false}（默认）保持现状：不校验审核身份。
 * {@code enabled=true} 时只有 {@code reviewer-user-ids} 中的用户可以查看审核原文与提交审核决策；
 * 白名单为空即 fail-closed（一律 40101）。真实 RBAC 落地后应替换为角色/权限点校验。</p>
 */
@Component
@ConfigurationProperties(prefix = "agenthub.rcagent.rbac")
@Data
public class RcaRbacProperties {

    /** 是否启用审核权限校验 */
    private boolean enabled = false;

    /** 可审核用户 ID 白名单 */
    private List<Long> reviewerUserIds = new ArrayList<>();
}
