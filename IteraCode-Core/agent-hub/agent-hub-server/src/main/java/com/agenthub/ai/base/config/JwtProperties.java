package com.agenthub.ai.base.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "agenthub.jwt")
@Data
public class JwtProperties {

    /**
     * 管理端生成jwt令牌相关配置
     */
    private String adminSecretKey;
    private long adminTtl;
    private String adminTokenName;

    /**
     * 用户端生成jwt令牌相关配置
     */
    private String userSecretKey;
    private long userTtl;
    private String userTokenName;

    /**
     * 认证开关（agenthub.jwt.enabled）。
     * <p>{@code false}（默认）= 免登录：不校验 token，一律使用 {@link #fixedUserId} 作为当前用户，
     * 便于内网/演示直连；{@code true} = 登录用户权限：必须携带有效 token，解析失败/缺失一律 401。</p>
     */
    private boolean enabled = false;

    /**
     * 免登录模式下使用的固定用户 id（agenthub.jwt.fixed-user-id）。
     * <p>仅作为审计/审核人标识，不校验是否存在于 tb_user。</p>
     */
    private long fixedUserId = 1522022L;

}
