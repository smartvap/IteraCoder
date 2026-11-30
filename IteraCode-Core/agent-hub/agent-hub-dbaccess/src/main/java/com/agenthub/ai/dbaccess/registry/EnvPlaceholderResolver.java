package com.agenthub.ai.dbaccess.registry;

import com.agenthub.ai.dbaccess.constant.DbAccessConstants;
import com.agenthub.ai.dbaccess.exception.DbAccessErrorCode;
import com.agenthub.ai.dbaccess.exception.DbAccessException;
import com.agenthub.ai.dbaccess.secret.SecretSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ${ENV} 占位符解析器（凭据脱敏：密码仅以引用形式解析，结果不落日志/异常/响应）。
 *
 * <p>查找链（先命中先用）：Spring 属性 → 系统环境变量 → 注册的 {@link SecretSource}。
 * 第三环用于「密文存在业务表里」的数据源，见该接口 javadoc。</p>
 */
@Component
public class EnvPlaceholderResolver {

    private static final Logger log = LoggerFactory.getLogger(EnvPlaceholderResolver.class);

    private static final Pattern ANY_PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)\\}");

    private final Environment environment;

    /** 可插拔密码来源；无实现时 Spring 注入空列表 */
    private final List<SecretSource> secretSources;

    public EnvPlaceholderResolver(Environment environment, List<SecretSource> secretSources) {
        this.environment = environment;
        this.secretSources = secretSources == null ? List.of() : secretSources;
    }

    /**
     * 解析密码引用：整串必须形如 ${ENV_VAR}。
     *
     * @param passwordRef 密码引用
     * @return 解析后的明文（仅进程内使用）
     * @throws DbAccessException 引用格式非法（PARAM_INVALID）或环境变量缺失（DS_NOT_READY，message 不含变量名）
     */
    public String resolvePasswordRef(String passwordRef) {
        if (passwordRef == null || passwordRef.isBlank()) {
            throw new DbAccessException(DbAccessErrorCode.DS_NOT_READY, "数据源未就绪：只读密码未配置");
        }
        Matcher matcher = DbAccessConstants.PASSWORD_REF_PATTERN.matcher(passwordRef.trim());
        if (!matcher.matches()) {
            throw DbAccessException.param("readonlyPasswordRef 必须为 ${ENV} 形式引用，禁止明文密码");
        }
        String varName = matcher.group(1);
        return lookupOrThrow(varName);
    }

    /**
     * 解析文本中全部 ${ENV} 占位（如 jdbc_url/账号中允许环境变量）。
     */
    public String resolveAll(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }
        Matcher matcher = ANY_PLACEHOLDER.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String value = lookupOrThrow(matcher.group(1));
            matcher.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 环境变量安全查找（不泄露变量名/值）。
     */
    private String lookupOrThrow(String varName) {
        Optional<String> value = lookup(varName);
        if (value.isEmpty()) {
            throw new DbAccessException(DbAccessErrorCode.DS_NOT_READY,
                    "数据源未就绪：依赖的环境变量未注入");
        }
        return value.get();
    }

    private Optional<String> lookup(String varName) {
        if (varName == null || varName.isBlank()) {
            return Optional.empty();
        }
        String fromEnv = environment.getProperty(varName);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Optional.of(fromEnv);
        }
        String fromSystem = System.getenv(varName);
        if (fromSystem != null && !fromSystem.isBlank()) {
            return Optional.of(fromSystem);
        }
        return lookupFromSources(varName);
    }

    /**
     * 逐个咨询可插拔来源。单个来源异常按「未命中」处理 —— 一个来源挂掉不该让整条解析链失败
     * （否则它认领范围之外的引用也会跟着解析不出来）。
     *
     * <p>日志只记来源类名，不记引用名与值（凭据禁出）。</p>
     */
    private Optional<String> lookupFromSources(String varName) {
        for (SecretSource source : secretSources) {
            try {
                Optional<String> value = source.resolve(varName);
                if (value != null && value.isPresent() && !value.get().isBlank()) {
                    return value;
                }
            } catch (Exception e) {
                log.warn("dbaccess: 密码来源解析异常（按未命中继续）: source={}", source.getClass().getSimpleName());
            }
        }
        return Optional.empty();
    }
}
