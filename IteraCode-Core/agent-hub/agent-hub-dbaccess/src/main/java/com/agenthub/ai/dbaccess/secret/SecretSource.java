package com.agenthub.ai.dbaccess.secret;

import java.util.Optional;

/**
 * 密码引用解析来源 SPI —— {@code ${...}} 查找链的最后一环。
 *
 * <p>背景：{@link com.agenthub.ai.dbaccess.registry.EnvPlaceholderResolver} 原本只查
 * Spring 属性与系统环境变量，导致「动态增长的数据源」每次加库都要去运维侧配环境变量。
 * 本 SPI 让「把密文存在自己的业务表里」的模块可以插进来，用同一个引用名解析出明文，
 * 而不必把密码复制到 {@code t_ds_config}（BR-002：注册表只持有引用）。</p>
 *
 * <p><b>实现约束（三条硬要求）</b>：</p>
 * <ol>
 *   <li>引用名不属于本来源的命名空间时<b>必须</b>返回 {@link Optional#empty()}，不得抛异常
 *       —— 解析链是「谁认领谁处理」，抛异常会让其它来源失去机会；</li>
 *   <li>返回值是明文，<b>不得</b>写入日志/异常 message/审计/任何响应；</li>
 *   <li>实现<b>不得</b>依赖 DataSource / JdbcTemplate —— 本模块是不带数据源的公共库，
 *       落库型来源应由上层（server）提供实现。</li>
 * </ol>
 *
 * @author ChatSQL
 */
public interface SecretSource {

    /**
     * 尝试解析引用名对应的明文密码。
     *
     * @param refName 引用名（已由调用方从 {@code ${...}} 中取出、去空白），非空
     * @return 解析出的明文；不认领 / 解析不出（如密文缺失或解密失败）返回 {@link Optional#empty()}
     */
    Optional<String> resolve(String refName);
}
