package com.agenthub.ai.reverse.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

/**
 * 逆向模块建表器。
 * <p>只在 MySQL 数据源下执行；DDL 单一来源为 {@code classpath:sql/reverse/reverse_init.sql}，
 * 避免 Java 里再抄一份导致漂移。非 MySQL（H2 等）跳过并给出提示。</p>
 * <p>之所以单独一个 Initializer 而不改 {@code base.config.DatabaseInitializer}：
 * 不动既有模块，且可用 {@code agenthub.reverse.enabled} 独立开关。</p>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "agenthub.reverse", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ReverseDatabaseInitializer implements ApplicationRunner {

    private static final String DDL_LOCATION = "sql/reverse/reverse_init.sql";

    private final DataSource dataSource;
    private final String dbUrl;

    public ReverseDatabaseInitializer(DataSource dataSource,
                                      @org.springframework.beans.factory.annotation.Value("${spring.datasource.url:}") String dbUrl) {
        this.dataSource = dataSource;
        this.dbUrl = dbUrl;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (dbUrl == null || !dbUrl.contains(":mysql:")) {
            log.info("[reverse] 非 MySQL 数据源，跳过逆向表初始化");
            return;
        }
        List<String> statements = loadStatements();
        if (statements.isEmpty()) {
            log.warn("[reverse] 未读取到 DDL：{}", DDL_LOCATION);
            return;
        }
        int ok = 0;
        try (Connection conn = dataSource.getConnection()) {
            for (String ddl : statements) {
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute(ddl);
                    ok++;
                }
            }
            // 【新增 2026-11-24】存量库补列：tb_reverse_job.source_packages
            // 为什么 Java 兜底：MySQL 没有 ADD COLUMN IF NOT EXISTS，CREATE TABLE IF NOT EXISTS
            // 对已存在的表不会补新列；且本初始化器逐条执行 DDL，单条 ALTER 失败（列已存在）
            // 会抛异常中断后续语句，故先查 information_schema 再决定是否 ALTER，保证幂等。
            ensureColumn(conn, "tb_reverse_job", "source_packages",
                    "ALTER TABLE `tb_reverse_job` ADD COLUMN `source_packages` TEXT NULL "
                            + "COMMENT '选中包文件列表 JSON，NULL=整目录'");
            // 【新增 2026-11-30】存量库补列：tb_reverse_job.llm_analyze（LLM 模块编排分析开关）
            ensureColumn(conn, "tb_reverse_job", "llm_analyze",
                    "ALTER TABLE `tb_reverse_job` ADD COLUMN `llm_analyze` TINYINT DEFAULT 0 "
                            + "COMMENT '入库后是否执行 LLM 模块编排分析'");
            // 【新增 2026-11-30】存量库补列：tb_reverse_class.module_name（LLM 分析回填）
            ensureColumn(conn, "tb_reverse_class", "module_name",
                    "ALTER TABLE `tb_reverse_class` ADD COLUMN `module_name` VARCHAR(512) NULL "
                            + "COMMENT 'LLM 编排分析回填的模块名（=module，供 join）'");
            log.info("[reverse] 表结构检查完成，执行 {} 条 DDL（共 {} 条）", ok, statements.size());
        } catch (Exception e) {
            log.error("[reverse] 表初始化失败：{}", e.getMessage(), e);
        }
    }

    /**
     * 【新增 2026-11-24】幂等补列：查 information_schema.COLUMNS 缺列才执行 ALTER。
     * 功能：存量库升级（老表无 source_packages 列）时自动补列，重复启动不重复 ALTER。
     * 原代码：无此方法（此前表结构只靠 CREATE TABLE IF NOT EXISTS，存量表加列需 DBA 手工执行）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    private void ensureColumn(Connection conn, String table, String column, String alterSql) {
        String sql = "SELECT COUNT(*) FROM information_schema.COLUMNS "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?";
        try (var ps = conn.prepareStatement(sql)) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (var rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(1) == 0) {
                    try (Statement stmt = conn.createStatement()) {
                        stmt.execute(alterSql);
                        log.info("[reverse] 已补列 {}.{}", table, column);
                    }
                }
            }
        } catch (Exception e) {
            log.error("[reverse] 补列 {}.{} 失败：{}", table, column, e.getMessage(), e);
        }
    }

    /**
     * 读取类路径 DDL 并按分号拆分。本文件不含存储过程，分隔安全。
     */
    private List<String> loadStatements() {
        List<String> list = new ArrayList<>();
        ClassPathResource resource = new ClassPathResource(DDL_LOCATION);
        if (!resource.exists()) {
            return list;
        }
        StringBuilder sb = new StringBuilder();
        try (InputStream in = resource.getInputStream();
             Scanner scanner = new Scanner(in, StandardCharsets.UTF_8)) {
            while (scanner.hasNextLine()) {
                String line = scanner.nextLine();
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                    continue;
                }
                sb.append(line).append('\n');
            }
        } catch (IOException e) {
            log.warn("[reverse] 读取 DDL 失败：{}", e.getMessage());
            return list;
        }
        for (String part : sb.toString().split(";")) {
            String stmt = part.trim();
            if (!stmt.isEmpty()) {
                list.add(stmt);
            }
        }
        return list;
    }
}
