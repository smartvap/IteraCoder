package com.agenthub.ai.base.config;

import com.agenthub.ai.base.common.ApplicationConstant;
import com.agenthub.ai.base.common.JwtTokenUserInterceptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 
 * @date
 */

@Configuration
public class ApplicationConfig implements WebMvcConfigurer {

    @Autowired
    private JwtTokenUserInterceptor jwtTokenUserInterceptor;

    /**
     * ETL中的DocumentTransformer的实现，将文本数据源转换为多个分割段落
     * @return
     */
    @Bean
    public TokenTextSplitter tokenTextSplitter() {
        return new TokenTextSplitter();
    }

    @Bean
    ChatClient chatclient(ChatClient.Builder builder){
        return builder.defaultSystem("你是一个乐于助人解决问题的AI机器人")
                .build();
    }


    /**
     * 注册拦截器
     * 【新增 2026-12-01】放行逆向产物预览文件流端点 /reverse/artifacts/preview/**：
     * 原代码：仅排除 login/register/Swagger 三类路径。
     * 问题：该端点设计为凭 URL 中一次性 preview-token 认证（ReverseJobService 签发，
     *       5 分钟过期、用后即焚），供 window.open 新窗口与结构图页 iframe 裸请求使用，
     *       裸请求无法携带 Authorization header；登录模式（agenthub.jwt.enabled=true）下
     *       会被本拦截器 401，预览失败。免登录模式（当前 enabled=false）不受影响，
     *       本放行使 token 机制在登录模式下按设计生效。
     *       仅放行该文件流端点，其余端点认证行为不变。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     * @param registry
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 注册用户JWT拦截器
        registry.addInterceptor(jwtTokenUserInterceptor)
                .addPathPatterns("/**") // 拦截所有请求
                .excludePathPatterns(ApplicationConstant.API_VERSION+"/user/login") // 排除用户登录接口拦截所有请求
                .excludePathPatterns(ApplicationConstant.API_VERSION+"/user/register") // 排除用户注册接口
                .excludePathPatterns(ApplicationConstant.API_VERSION+"/reverse/artifacts/preview/**") // 【新增 2026-12-01】凭 URL 一次性 preview-token 认证的预览文件流，裸请求免 Authorization header
                .excludePathPatterns("/doc.html", "/webjars/**", "/swagger-resources/**", "/v3/api-docs/**"); // 排除Swagger相关路径
    }
}