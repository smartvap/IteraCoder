package com.agenthub.ai.sqlchat.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * ChatSQL 表结构初始化。
 *
 * <p>为什么单独写一个 {@code ApplicationRunner}：{@code base.config.DatabaseInitializer} 的 DDL
 * 是硬编码在私有方法 {@code getTableDDL()} 里的，新增表必须改那个既有类；本模块约定「只新增类」，
 * 因此按同样套路自建一个启动器，只建 ChatSQL 自己的表。</p>
 *
 * <p>建表失败只告警不阻断启动：ChatSQL 相关接口会返回错误，主应用不受影响。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Component
@Order(1)
public class SqlChatSchemaInitializer implements ApplicationRunner {

    /** MySQL 方言 DDL（OceanBase MySQL 模式同样适用） */
    private static final String MYSQL_DDL = """
            CREATE TABLE IF NOT EXISTS sqlchat_datasource (
              id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
              name            VARCHAR(128) NOT NULL COMMENT '数据源展示名称',
              type            VARCHAR(32)  NOT NULL COMMENT '数据源类型',
              host            VARCHAR(255) NOT NULL COMMENT '主机地址',
              port            INT          NOT NULL COMMENT '端口',
              database_name   VARCHAR(128) NOT NULL COMMENT '库名',
              schema_name     VARCHAR(128) DEFAULT NULL COMMENT 'schema 名',
              username        VARCHAR(128) NOT NULL COMMENT '登录用户名',
              password_cipher VARCHAR(512) DEFAULT NULL COMMENT '密码密文(AES/Base64)',
              extra_params    VARCHAR(512) DEFAULT NULL COMMENT '附加 JDBC 参数',
              enabled         TINYINT      NOT NULL DEFAULT 1 COMMENT '是否启用',
              create_time     DATETIME     DEFAULT NULL COMMENT '创建时间',
              update_time     DATETIME     DEFAULT NULL COMMENT '更新时间',
              PRIMARY KEY (id),
              UNIQUE KEY uk_sqlchat_ds_name (name)
            ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'ChatSQL 数据源配置'
            """;

    /** H2 方言 DDL（去掉 ENGINE / COMMENT / 前缀索引写法，便于本地 profile 启动） */
    private static final String H2_DDL = """
            CREATE TABLE IF NOT EXISTS sqlchat_datasource (
              id              BIGINT       NOT NULL AUTO_INCREMENT,
              name            VARCHAR(128) NOT NULL,
              type            VARCHAR(32)  NOT NULL,
              host            VARCHAR(255) NOT NULL,
              port            INT          NOT NULL,
              database_name   VARCHAR(128) NOT NULL,
              schema_name     VARCHAR(128) DEFAULT NULL,
              username        VARCHAR(128) NOT NULL,
              password_cipher VARCHAR(512) DEFAULT NULL,
              extra_params    VARCHAR(512) DEFAULT NULL,
              enabled         TINYINT      NOT NULL DEFAULT 1,
              create_time     TIMESTAMP    DEFAULT NULL,
              update_time     TIMESTAMP    DEFAULT NULL,
              PRIMARY KEY (id),
              CONSTRAINT uk_sqlchat_ds_name UNIQUE (name)
            )
            """;

    /** 问答任务表（MySQL）：事件 JSON 是重放续传的全部依据，所以用 MEDIUMTEXT 而不是 TEXT */
    private static final String MYSQL_TASK_DDL = """
            CREATE TABLE IF NOT EXISTS sqlchat_task (
              task_id       VARCHAR(64)   NOT NULL COMMENT '任务 id（前端生成，刷新后据此续接）',
              session_id    VARCHAR(64)   DEFAULT NULL COMMENT '前端会话 id',
              datasource_id BIGINT        NOT NULL COMMENT '数据源 id',
              question      VARCHAR(2000) NOT NULL COMMENT '用户提问',
              tables        VARCHAR(2000) DEFAULT NULL COMMENT '注入表名（逗号分隔）',
              model         VARCHAR(128)  DEFAULT NULL COMMENT '模型 Bean 名',
              status        VARCHAR(16)   NOT NULL COMMENT 'running / done / error',
              events        MEDIUMTEXT    DEFAULT NULL COMMENT 'SSE 事件 JSON 数组（重放用）',
              create_time   DATETIME      DEFAULT NULL COMMENT '创建时间',
              update_time   DATETIME      DEFAULT NULL COMMENT '更新时间',
              PRIMARY KEY (task_id),
              KEY idx_sqlchat_task_session (session_id, create_time)
            ) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'ChatSQL 问答任务（支持刷新续接）'
            """;

    /** 问答任务表（H2）：H2 不支持 MEDIUMTEXT / 前缀索引写法 */
    private static final String H2_TASK_DDL = """
            CREATE TABLE IF NOT EXISTS sqlchat_task (
              task_id       VARCHAR(64)   NOT NULL,
              session_id    VARCHAR(64)   DEFAULT NULL,
              datasource_id BIGINT        NOT NULL,
              question      VARCHAR(2000) NOT NULL,
              tables        VARCHAR(2000) DEFAULT NULL,
              model         VARCHAR(128)  DEFAULT NULL,
              status        VARCHAR(16)   NOT NULL,
              events        CLOB          DEFAULT NULL,
              create_time   TIMESTAMP     DEFAULT NULL,
              update_time   TIMESTAMP     DEFAULT NULL,
              PRIMARY KEY (task_id)
            )
            """;

    /**
     * 把上次进程残留的 running 任务标成 error。
     *
     * <p>生成流活在进程内存里，进程一重启就没了；不标记的话这些行会永远显示「生成中」。</p>
     */
    private static final String STALE_RUNNING_CLEANUP =
            "UPDATE sqlchat_task SET status = 'error', update_time = NOW() WHERE status = 'running'";

    private final DataSource dataSource;

    /** 应用自身的数据源 url，用于判断方言 */
    private final String dbUrl;

    public SqlChatSchemaInitializer(DataSource dataSource,
                                    @Value("${spring.datasource.url:}") String dbUrl) {
        this.dataSource = dataSource;
        this.dbUrl = dbUrl;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> ddls = pickDdl();
        if (ddls == null) {
            log.info("ChatSQL 跳过建表：未识别的应用数据源 url={}", maskUrl(dbUrl));
            return;
        }
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement()) {
            for (String ddl : ddls) {
                try {
                    st.execute(ddl);
                } catch (SQLException e) {
                    // 单条失败不跳过其余：表结构检查互相独立
                    log.warn("ChatSQL 执行 DDL 失败（不影响主应用启动）: {}", e.getMessage());
                }
            }
            log.info("ChatSQL 表检查完成: sqlchat_datasource, sqlchat_task");
        } catch (SQLException e) {
            log.warn("ChatSQL 建表失败（不影响主应用启动）: {}", e.getMessage());
        }
    }

    /**
     * 按应用自身数据库类型选择 DDL。
     *
     * @return 需要执行的语句列表；不支持的数据库返回 null
     */
    private List<String> pickDdl() {
        if (dbUrl == null || dbUrl.isBlank()) {
            return null;
        }
        String lower = dbUrl.toLowerCase();
        if (lower.contains(":mysql:")) {
            return List.of(MYSQL_DDL, MYSQL_TASK_DDL, STALE_RUNNING_CLEANUP);
        }
        if (lower.contains(":h2:")) {
            return List.of(H2_DDL, H2_TASK_DDL, STALE_RUNNING_CLEANUP);
        }
        return null;
    }

    /**
     * 脱敏 url 中的账号密码，避免日志泄漏。
     */
    private String maskUrl(String url) {
        if (url == null) {
            return "";
        }
        return url.replaceAll("//[^/@]*@", "//***@");
    }
}
