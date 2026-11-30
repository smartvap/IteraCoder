package com.agenthub.ai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring Boot 启动类
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-11-30
 * 恢复说明: 原文件被误删，按原内容重建（@EnableScheduling 保留，逆向模块预览 token 的 @Scheduled 定时清理依赖它）
 */
@SpringBootApplication
@EnableScheduling
public class AgentHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentHubApplication.class, args);
    }

}
