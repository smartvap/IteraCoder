package com.agenthub.ai.sqlchat.secret;

import com.agenthub.ai.dbaccess.secret.SecretSource;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.mapper.SqlChatDatasourceMapper;
import com.agenthub.ai.sqlchat.service.SqlChatCryptoService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 让治理层（dbaccess 运行时）从智能体库取密码的 {@link SecretSource} 实现。
 *
 * <p>为什么需要它：归因分析智能体页是数据源的录入口，库会持续增加；若每个库都要运维侧配一个环境变量，
 * 加库就成了跨团队流程。本实现把 {@code ${SQLCHAT_DS_n_PWD}} 解析成
 * {@code sqlchat_datasource.password_cipher} 解密后的明文，于是 `t_ds_config` 仍只持有引用，
 * 而密码真源只有一处（智能体库的密文列）。</p>
 *
 * <p><b>越界控制</b>：只认领自己写的引用名（{@code SQLCHAT_DS_{数字}_PWD}），其余一律
 * {@link Optional#empty()} 交回解析链，故治理层自建数据源的 {@code ${DBACCESS_DS_X_PWD}}
 * 语义完全不受影响。</p>
 *
 * <p><b>为什么不缓存</b>：本方法只在连接池构建时被调用，而 {@code DataSourceRegistry} 已按 ds_id
 * 缓存池（仅在数据源变更时重建），因此调用频率极低 —— 一次主键查询 + 一次 AES 解密的成本可忽略，
 * 加缓存只会引入「改密码后读到旧值」的风险。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Component
public class SqlChatSecretSource implements SecretSource {

    /** 与 {@code SqlChatDsRegistrySync.toConfig} 写入的引用名严格对应 */
    static final Pattern REF_PATTERN = Pattern.compile("^SQLCHAT_DS_(\\d+)_PWD$");

    private final SqlChatDatasourceMapper datasourceMapper;
    private final SqlChatCryptoService cryptoService;

    public SqlChatSecretSource(SqlChatDatasourceMapper datasourceMapper,
                               SqlChatCryptoService cryptoService) {
        this.datasourceMapper = datasourceMapper;
        this.cryptoService = cryptoService;
    }

    @Override
    public Optional<String> resolve(String refName) {
        if (refName == null) {
            return Optional.empty();
        }
        Matcher matcher = REF_PATTERN.matcher(refName.trim());
        if (!matcher.matches()) {
            return Optional.empty();
        }
        Long id;
        try {
            id = Long.valueOf(matcher.group(1));
        } catch (NumberFormatException e) {
            // 位数超 long 的引用名，不是我们写的
            return Optional.empty();
        }
        SqlChatDatasource ds = datasourceMapper.selectById(id);
        if (ds == null) {
            return Optional.empty();
        }
        String cipher = ds.getPasswordCipher();
        if (cipher == null || cipher.isBlank()) {
            return Optional.empty();
        }
        String plain = cryptoService.decryptQuietly(cipher);
        if (plain == null || plain.isEmpty()) {
            // 只记 id；密文可能来自另一把密钥（未迁移），交给上层报「未就绪」
            log.warn("ChatSQL 密码来源：数据源 {} 的密文解密失败（可尝试重新保存该数据源）", id);
            return Optional.empty();
        }
        return Optional.of(plain);
    }
}
