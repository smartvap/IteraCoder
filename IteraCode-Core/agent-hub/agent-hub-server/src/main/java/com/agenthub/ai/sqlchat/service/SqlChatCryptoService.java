package com.agenthub.ai.sqlchat.service;

import cn.hutool.core.util.CharsetUtil;
import cn.hutool.crypto.SecureUtil;
import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.crypto.symmetric.AES;
import com.agenthub.ai.base.common.ErrorCode;
import com.agenthub.ai.base.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * ChatSQL 数据源密码加解密。
 *
 * <p>库密码不落明文：入库前 AES 加密（Base64），连接时解密。</p>
 *
 * <p><b>密钥必须显式配置</b>（{@code sqlchat.crypto-key}）：本方案之后，能解密这个密钥就等于
 * 能拿到全区所有数据源的密码，因此不允许再依赖内置默认值。拒绝启动由
 * {@code SqlChatCryptoKeyGate} 统一把关（本类只提供判定，便于单测）。</p>
 *
 * <p>ponytail: 使用 AES/ECB/PKCS5Padding（hutool {@code SecureUtil.aes} 默认），
 * 无 IV、同明文同密文。升级路径：改 {@code AES(Mode.GCM, ...)} 并在密文里带上随机 IV。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Component
public class SqlChatCryptoService {

    /**
     * 历史内置默认密钥：<b>仅用于把存量密文迁移到显式密钥下</b>，不再用于加密新数据。
     *
     * <p>待所有环境迁移完成（`decryptLegacyQuietly` 再无命中）后，应连同该方法一起删除。</p>
     */
    static final String LEGACY_DEFAULT_KEY = "agenthub-sqlchat-default-key";

    private final AES aes;

    /** 历史默认密钥对应的解密器，仅迁移使用 */
    private final AES legacyAes;

    /** 配置的密钥是否显式且非默认值 */
    private final boolean keyExplicit;

    public SqlChatCryptoService(@Value("${sqlchat.crypto-key:}") String keyStr) {
        this.keyExplicit = keyStr != null && !keyStr.isBlank() && !LEGACY_DEFAULT_KEY.equals(keyStr);
        // 未显式配置时仍回落历史默认值，保证「闸门未装配」的极端情况下行为与旧版一致；
        // 是否允许启动由 SqlChatCryptoKeyGate 决定，本类不抛异常（避免污染单测与其它使用方）。
        this.aes = aesOf(keyExplicit ? keyStr : LEGACY_DEFAULT_KEY);
        this.legacyAes = aesOf(LEGACY_DEFAULT_KEY);
    }

    /** 任意长度字符串 → SHA-256 → 32 字节，满足 AES-256 密钥长度要求 */
    private static AES aesOf(String keyStr) {
        return SecureUtil.aes(DigestUtil.sha256(keyStr.getBytes(StandardCharsets.UTF_8)));
    }

    /** 密钥是否已显式配置（供启动闸门判定） */
    public boolean isKeyExplicit() {
        return keyExplicit;
    }

    /**
     * 加密明文密码。
     *
     * @param plain 明文，空则返回 null
     * @return Base64 密文
     */
    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            return null;
        }
        return aes.encryptBase64(plain, CharsetUtil.CHARSET_UTF_8);
    }

    /**
     * 用当前密钥解密密文密码（运行期路径）。
     *
     * @param cipher Base64 密文，空则返回 null
     * @return 明文；解密失败返回 null 并记一条 WARN（避免因单条脏数据导致整页不可用）
     */
    public String decrypt(String cipher) {
        if (cipher == null || cipher.isEmpty()) {
            return null;
        }
        String plain = tryDecrypt(aes, cipher);
        if (plain == null) {
            log.warn("ChatSQL 数据源密码解密失败，请重新保存该数据源");
        }
        return plain;
    }

    /** 用当前密钥解密，失败静默返回 null（供迁移探测用，避免逐行刷 WARN） */
    public String decryptQuietly(String cipher) {
        return tryDecrypt(aes, cipher);
    }

    /** 用历史默认密钥解密，失败静默返回 null（仅存量迁移用） */
    public String decryptLegacyQuietly(String cipher) {
        return tryDecrypt(legacyAes, cipher);
    }

    private String tryDecrypt(AES key, String cipher) {
        if (cipher == null || cipher.isBlank()) {
            return null;
        }
        try {
            return key.decryptStr(cipher, CharsetUtil.CHARSET_UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 加解密自检（供启动闸门调用）。
     */
    public void assertUsable() {
        String probe = "probe-" + System.currentTimeMillis();
        if (!probe.equals(decrypt(encrypt(probe)))) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "ChatSQL 密码加解密自检失败，请检查 sqlchat.crypto-key 配置");
        }
    }
}
