package com.agenthub.ai.system.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/**
 * 系统设置模块 MyBatis 扫描配置
 *
 * <p>原代码：无此配置——system 为新增模块。
 * 问题/新增原因：本项目按 brownfield 约束各模块使用独立 @MapperScan
 * （参照 datasource 的 DsMybatisConfig、rcagent 的 AttributionMybatisConfig），
 * 不改存量扫描包，单独追加 system.mapper 扫描（多 @MapperScan 由 Spring 按包合并）。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Configuration
@MapperScan("com.agenthub.ai.system.mapper")
public class SystemMybatisConfig {
}
