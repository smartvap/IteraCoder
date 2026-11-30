package com.agenthub.ai.sqlchat.config;

import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.mapper.SqlChatDatasourceMapper;
import com.agenthub.ai.sqlchat.service.SqlChatCryptoService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;

/**
 * 存量密码密文一次性迁移：把用历史内置默认密钥加密的行，改用当前显式密钥重新加密。
 *
 * <p>背景：{@code sqlchat.crypto-key} 此前从未配置过，因此存量密文都用默认密钥加密；
 * 一旦开始强制显式密钥，这些行就解不开了（`/sql-chat` 会连不上库）。本 Runner 兜住这次切换。</p>
 *
 * <p>排在 {@code @Order(3)}：晚于建表（{@code @Order(1)}）与登记（{@code @Order(2)}），
 * 保证 `sqlchat_datasource` 一定存在。<b>best-effort</b>：任何失败只告警，绝不阻断启动。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Component
@Order(3)
public class SqlChatCryptoMigration implements ApplicationRunner {

    private final SqlChatDatasourceMapper datasourceMapper;
    private final SqlChatCryptoService cryptoService;

    public SqlChatCryptoMigration(SqlChatDatasourceMapper datasourceMapper,
                                  SqlChatCryptoService cryptoService) {
        this.datasourceMapper = datasourceMapper;
        this.cryptoService = cryptoService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!cryptoService.isKeyExplicit()) {
            // 正常情况下闸门已拦下启动；这里只做防御，不重复报错
            return;
        }
        int migrated = 0;
        int unreadable = 0;
        try {
            List<SqlChatDatasource> rows = datasourceMapper.selectList(null);
            for (SqlChatDatasource ds : rows) {
                String cipher = ds.getPasswordCipher();
                if (cipher == null || cipher.isBlank()) {
                    continue;
                }
                // 已能用当前密钥解开 → 无需迁移（幂等）
                if (cryptoService.decryptQuietly(cipher) != null) {
                    continue;
                }
                String legacyPlain = cryptoService.decryptLegacyQuietly(cipher);
                if (legacyPlain == null) {
                    unreadable++;
                    continue;
                }
                ds.setPasswordCipher(cryptoService.encrypt(legacyPlain));
                ds.setUpdateTime(new Date());
                datasourceMapper.updateById(ds);
                migrated++;
            }
        } catch (Exception e) {
            // 表不存在 / 查询失败等：不影响启动
            log.warn("ChatSQL 存量密码密文迁移未执行（不影响启动）: {}", e.getMessage());
            return;
        }
        if (migrated > 0) {
            log.info("ChatSQL 存量密码密文已用当前密钥重新加密: {} 条", migrated);
        }
        if (unreadable > 0) {
            log.warn("ChatSQL 有 {} 条密文既不能用当前密钥也不能用历史默认密钥解开（需重新保存该数据源）", unreadable);
        }
    }
}
