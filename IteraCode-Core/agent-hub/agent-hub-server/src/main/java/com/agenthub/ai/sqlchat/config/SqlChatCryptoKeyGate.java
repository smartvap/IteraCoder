package com.agenthub.ai.sqlchat.config;

import com.agenthub.ai.sqlchat.service.SqlChatCryptoService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 密码密钥闸门：{@code sqlchat.crypto-key} 未显式配置就拒绝启动。
 *
 * <p>为什么必须硬拦：本方案让治理层通过智能体库里的密文取库密码，于是「能解密该密钥」等于
 * 「能拿到全区所有数据源的密码」。历史内置默认值是公开字符串，一旦漏配就等于明文存储。</p>
 *
 * <p>刻意排在 {@code @Order(0)}：早于建表与其它 Runner —— 无论数据库是否就绪，密钥没配好都不该放行。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Component
@Order(0)
public class SqlChatCryptoKeyGate implements ApplicationRunner {

    private final SqlChatCryptoService cryptoService;

    public SqlChatCryptoKeyGate(SqlChatCryptoService cryptoService) {
        this.cryptoService = cryptoService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!cryptoService.isKeyExplicit()) {
            throw new IllegalStateException(
                    "拒绝启动：sqlchat.crypto-key 未显式配置（为空或仍为内置默认值）。"
                            + "库密码密文依赖该密钥保护，请注入环境变量 SQLCHAT_CRYPTO_KEY "
                            + "或在配置文件中设置 sqlchat.crypto-key。");
        }
        cryptoService.assertUsable();
        log.info("ChatSQL 密码密钥已显式配置且加解密自检通过");
    }
}
