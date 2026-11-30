package com.agenthub.ai.sqlchat.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/**
 * ChatSQL 模块的 MyBatis Mapper 扫描配置。
 *
 * <p>为什么需要它：{@code base.config.MyBatisPlusConfig} 上已显式声明
 * {@code @MapperScan({"com.agenthub.ai.base.mapper", "com.agenthub.ai.workflow.mapper"})}；
 * 一旦容器里存在 {@code MapperScannerConfigurer}，mybatis-spring-boot-starter 的
 * 「自动扫描 {@code @Mapper}」兜底逻辑就会退让，导致本包的 Mapper 即使标了 {@code @Mapper}
 * 也不会被注册（实测启动报 No qualifying bean of type SqlChatDatasourceMapper）。</p>
 *
 * <p>所以这里补一个只扫本包的 {@code @MapperScan}，两个扫描器扫描的包不重叠，不冲突；
 * 这样就不用去改既有的 {@code MyBatisPlusConfig}。</p>
 *
 * @author ChatSQL
 */
@Configuration
@MapperScan("com.agenthub.ai.sqlchat.mapper")
public class SqlChatMyBatisConfig {
}
