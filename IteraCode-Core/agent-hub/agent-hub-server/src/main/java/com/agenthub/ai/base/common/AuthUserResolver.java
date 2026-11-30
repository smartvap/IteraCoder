package com.agenthub.ai.base.common;

import com.agenthub.ai.base.config.JwtProperties;
import com.agenthub.ai.base.constant.JwtClaimsConstant;
import com.agenthub.ai.base.utils.JwtUtil;
import io.jsonwebtoken.Claims;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 当前登录用户的统一解析入口（Servlet 拦截器与 WebFlux 过滤器共用，避免两处实现分叉）。
 *
 * <p>两种模式，由 {@code agenthub.jwt.enabled} 控制：</p>
 * <ul>
 *   <li><b>免登录</b>（{@code enabled=false}，默认）：不校验 token，恒返回
 *       {@code agenthub.jwt.fixed-user-id}（默认 1522022），保证内网/演示直连可用。</li>
 *   <li><b>登录用户</b>（{@code enabled=true}）：必须携带有效 token，
 *       从 claims 取 {@link JwtClaimsConstant#USER_ID}；缺失/过期/签名错误一律返回 {@code null}，
 *       由调用方回 401。</li>
 * </ul>
 *
 * <p>调用方必须先处理 {@code null}（视为未认证），再写入 {@code BaseContext}。</p>
 */
@Component
@Slf4j
public class AuthUserResolver {

    @Autowired
    private JwtProperties jwtProperties;

    /**
     * 解析当前请求的用户 id。
     *
     * @param rawToken 原始请求头值（可为 {@code null}，允许带 {@code Bearer } 前缀）
     * @return 用户 id；登录模式下未认证返回 {@code null}
     * @throws io.jsonwebtoken.JwtException token 非法/过期（含 {@code ExpiredJwtException}）
     */
    public Long resolveUserId(String rawToken) {
        if (!jwtProperties.isEnabled()) {
            return jwtProperties.getFixedUserId();
        }
        String token = stripBearer(rawToken);
        if (token == null || token.isBlank()) {
            log.warn("登录模式（agenthub.jwt.enabled=true）：请求未携带 token，拒绝访问");
            return null;
        }
        Claims claims = JwtUtil.parseJWT(jwtProperties.getUserSecretKey(), token);
        Object userId = claims.get(JwtClaimsConstant.USER_ID);
        if (userId == null) {
            log.warn("登录模式：token 缺少 {} 声明，拒绝访问", JwtClaimsConstant.USER_ID);
            return null;
        }
        try {
            return Long.valueOf(userId.toString());
        } catch (NumberFormatException e) {
            log.warn("登录模式：token 中 {} 非法: {}", JwtClaimsConstant.USER_ID, userId);
            return null;
        }
    }

    /** 去掉 {@code Bearer } 前缀（大小写不敏感） */
    static String stripBearer(String token) {
        if (token == null) {
            return null;
        }
        String trimmed = token.trim();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).trim();
        }
        return trimmed;
    }
}
