package com.agenthub.ai.base.common;

import com.agenthub.ai.base.config.JwtProperties;
import com.agenthub.ai.base.constant.JwtClaimsConstant;
import com.agenthub.ai.base.utils.JwtUtil;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link AuthUserResolver} 两种模式的认证语义：免登录固定用户 / 登录模式校验 token。
 */
class AuthUserResolverTest {

    private static final String SECRET = "agent_jwt_secret_key_for_user_access_256_bits_required";
    private static final String OTHER_SECRET = "another_secret_key_that_is_definitely_different_32b";

    private AuthUserResolver resolver;
    private JwtProperties properties;

    @BeforeEach
    void setUp() {
        properties = new JwtProperties();
        properties.setUserSecretKey(SECRET);
        properties.setUserTtl(7_200_000L);
        properties.setUserTokenName("authorization");
        resolver = new AuthUserResolver();
        ReflectionTestUtils.setField(resolver, "jwtProperties", properties);
    }

    private static String token(String secret, Long userId) {
        Map<String, Object> claims = new HashMap<>();
        claims.put(JwtClaimsConstant.USER_ID, userId);
        return JwtUtil.createJWT(secret, 7_200_000L, claims);
    }

    @Test
    @DisplayName("免登录模式：无 token 也返回固定用户")
    void disabledModeIgnoresToken() {
        properties.setEnabled(false);
        properties.setFixedUserId(1522022L);
        assertEquals(1522022L, resolver.resolveUserId(null));
        assertEquals(1522022L, resolver.resolveUserId("Bearer garbage"));
    }

    @Test
    @DisplayName("登录模式：未携带 token 视为未认证，返回 null")
    void enabledModeRejectsMissingToken() {
        properties.setEnabled(true);
        assertNull(resolver.resolveUserId(null));
        assertNull(resolver.resolveUserId("   "));
    }

    @Test
    @DisplayName("登录模式：有效 token 取其 userId，Bearer 前缀可选")
    void enabledModeReadsUserIdFromToken() {
        properties.setEnabled(true);
        assertEquals(666497L, resolver.resolveUserId(token(SECRET, 666497L)));
        assertEquals(666497L, resolver.resolveUserId("Bearer " + token(SECRET, 666497L)));
    }

    @Test
    @DisplayName("登录模式：伪造/过期签名一律拒绝")
    void enabledModeRejectsForgedToken() {
        properties.setEnabled(true);
        assertThrows(JwtException.class, () -> resolver.resolveUserId(token(OTHER_SECRET, 1L)));
        assertThrows(JwtException.class, () -> resolver.resolveUserId("not-a-jwt"));
    }

    @Test
    @DisplayName("登录模式：token 缺少 userId 声明视为未认证")
    void enabledModeRejectsTokenWithoutUserIdClaim() {
        properties.setEnabled(true);
        String noClaim = JwtUtil.createJWT(SECRET, 7_200_000L, new HashMap<>());
        assertNull(resolver.resolveUserId(noClaim));
    }

    @Test
    @DisplayName("Bearer 前缀剥离：大小写不敏感")
    void stripBearerIsCaseInsensitive() {
        assertEquals("abc", AuthUserResolver.stripBearer("bearer abc"));
        assertEquals("abc", AuthUserResolver.stripBearer("  Bearer   abc "));
        assertEquals("abc", AuthUserResolver.stripBearer("abc"));
        assertNull(AuthUserResolver.stripBearer(null));
    }
}
