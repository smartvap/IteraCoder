package com.agenthub.ai.base.common;

import com.agenthub.ai.base.config.JwtProperties;
import com.agenthub.ai.base.constant.JwtClaimsConstant;
import com.agenthub.ai.base.context.BaseContext;
import com.agenthub.ai.base.utils.JwtUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;


/**
 * jwt令牌校验的拦截器
 */
@Component
@Slf4j
public class JwtTokenUserInterceptor implements HandlerInterceptor {

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private AuthUserResolver authUserResolver;

    /**
     * 校验jwt
     *
     * <p>免登录模式（{@code agenthub.jwt.enabled=false}，默认）不校验 token，固定用户即可；
     * 登录模式必须携带有效 token，否则 401。解析逻辑统一在 {@link AuthUserResolver}。</p>
     *
     * @param request
     * @param response
     * @param handler
     * @return
     * @throws Exception
     */
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        //判断当前拦截到的是Controller的方法还是其他资源
        if (!(handler instanceof HandlerMethod)) {
            //当前拦截到的不是动态方法，直接放行
            return true;
        }

        //1、从请求头中获取令牌
        String token = request.getHeader(jwtProperties.getUserTokenName());

        //2、校验令牌并解析当前用户
        Long userId;
        try {
            userId = authUserResolver.resolveUserId(token);
        } catch (ExpiredJwtException ex) {
            log.warn("JWT token 已过期: {}", ex.getMessage());
            response.setStatus(401);
            return false;
        } catch (Exception ex) {
            log.warn("JWT token 解析失败: {}", ex.getMessage());
            response.setStatus(401);
            return false;
        }
        if (userId == null) {
            //3、未认证：登录模式下 token 缺失/非法
            response.setStatus(401);
            return false;
        }
        BaseContext.setCurrentId(userId);
        //4、通过，放行
        return true;
    }

    /**
     * 请求结束清理线程上下文，避免 Tomcat 线程复用导致身份串号。
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        BaseContext.removeCurrentId();
    }
}

