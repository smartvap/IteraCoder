package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.base.common.ErrorCode;
import com.agenthub.ai.base.exception.BusinessException;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.vo.SqlChatDatabaseVO;
import com.agenthub.ai.sqlchat.vo.SqlChatExecuteVO;
import com.agenthub.ai.sqlchat.vo.SqlChatSchemaVO;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ChatSQL 通用 JDBC 服务：连接池管理 + 表结构读取 + 只读执行取数。
 *
 * <p>合并成一个类是因为三者共用同一份「按数据源 id 缓存的连接池」，拆开反而要来回传池。</p>
 *
 * <p><b>驱动支持现状</b>：工程只内置 {@code mysql-connector-j}，因此当前仅支持
 * {@code MYSQL} 与 {@code OCEANBASE}（OceanBase MySQL 模式走 MySQL 协议）。其余类型
 * （Oracle / PostgreSQL / SQLServer / DM / KingBase）需要先引入对应 JDBC 驱动再加分支。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Service
public class SqlChatJdbcService {

    /** 只支持 MySQL 协议，驱动类固定 */
    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";

    /** 表结构缓存有效期（10 分钟），避免每次提问都全库扫元数据 */
    private static final long SCHEMA_CACHE_TTL_MS = 10 * 60 * 1000L;

    /** 单次查询默认超时（秒） */
    private static final int QUERY_TIMEOUT_SECONDS = 60;

    private final SqlChatCryptoService cryptoService;

    /** 数据源 id -> 连接池 */
    private final Map<Long, HikariDataSource> pools = new ConcurrentHashMap<>();

    /** 表结构缓存：key = {@code 数据源id|库1,库2} */
    private final Map<String, CachedSchema> schemaCache = new ConcurrentHashMap<>();

    /** 表结构缓存条目 */
    private record CachedSchema(SqlChatSchemaVO schema, long loadedAt) {
    }

    public SqlChatJdbcService(SqlChatCryptoService cryptoService) {
        this.cryptoService = cryptoService;
    }

    // ==================== 连接池 ====================

    /**
     * 获取（或创建）某数据源的连接池。
     */
    public HikariDataSource getPool(SqlChatDatasource ds) {
        if (ds == null || ds.getId() == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "数据源不存在");
        }
        return pools.computeIfAbsent(ds.getId(), id -> createPool(ds));
    }

    /**
     * 丢弃某数据源的连接池（数据源被修改或删除后调用）。
     */
    public void evict(Long datasourceId) {
        if (datasourceId == null) {
            return;
        }
        invalidateSchema(datasourceId);
        HikariDataSource pool = pools.remove(datasourceId);
        if (pool != null) {
            try {
                pool.close();
            } catch (Exception e) {
                log.warn("ChatSQL 关闭连接池失败: id={}, err={}", datasourceId, e.getMessage());
            }
        }
    }

    /**
     * 测试连通性。
     *
     * @return 耗时（毫秒）
     */
    public long testConnection(SqlChatDatasource ds) {
        long start = System.currentTimeMillis();
        HikariDataSource pool = getPool(ds);
        try (Connection conn = pool.getConnection()) {
            if (!conn.isValid(5)) {
                throw new BusinessException(ErrorCode.OPERATION_ERROR, "连接无效（isValid 返回 false）");
            }
            return System.currentTimeMillis() - start;
        } catch (SQLException e) {
            // 测试失败要把池丢掉，否则坏配置会被一直复用
            evict(ds.getId());
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "连接失败: " + e.getMessage());
        }
    }

    /**
     * 创建连接池。
     */
    private HikariDataSource createPool(SqlChatDatasource ds) {
        String url = buildJdbcUrl(ds);
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("sqlchat-" + ds.getId());
        cfg.setDriverClassName(MYSQL_DRIVER);
        cfg.setJdbcUrl(url);
        cfg.setUsername(ds.getUsername());
        cfg.setPassword(cryptoService.decrypt(ds.getPasswordCipher()));
        // 元数据查询与取数都是只读场景，池开小一点，避免拖垮目标库
        cfg.setMaximumPoolSize(3);
        // 远程库（跨网段 OceanBase/MySQL）冷建连含 TCP+TLS+认证耗时可达 10s 以上，
        // minimumIdle=1 保一条热连接，避免每次空闲 60s 后退化到冷建连
        cfg.setMinimumIdle(1);
        cfg.setConnectionTimeout(30_000);
        cfg.setValidationTimeout(5_000);
        cfg.setIdleTimeout(60_000);
        cfg.setMaxLifetime(300_000);
        // 只读连接：驱动支持时会在会话级别禁止写操作
        // ponytail: 这是 best-effort（MySQL Connector/J 底层是 SET SESSION TRANSACTION READ ONLY），
        // 真正的拦截靠 SqlChatSqlValidator，别把它当唯一防线
        cfg.setReadOnly(true);
        return new HikariDataSource(cfg);
    }

    /**
     * 拼接 JDBC URL。
     *
     * <p>只放行 MySQL 协议；其他类型明确报错，而不是拼一个连不上的 URL 让用户猜。</p>
     */
    static String buildJdbcUrl(SqlChatDatasource ds) {
        String type = ds.getType() == null ? "MYSQL" : ds.getType().toUpperCase(Locale.ROOT);
        if (!"MYSQL".equals(type) && !"OCEANBASE".equals(type)) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR,
                    "暂不支持的数据源类型 " + type + "（当前仅内置 MySQL 驱动；Oracle/PostgreSQL/SQLServer/DM/KingBase 需先引入对应 JDBC 驱动）");
        }
        StringBuilder sb = new StringBuilder("jdbc:mysql://")
                .append(ds.getHost()).append(':').append(ds.getPort())
                .append('/').append(ds.getDatabaseName());
        String extra = ds.getExtraParams();
        if (extra != null && !extra.isBlank()) {
            sb.append(extra.startsWith("?") ? extra : "?" + extra);
        }
        return sb.toString();
    }

    @PreDestroy
    public void closeAll() {
        pools.values().forEach(p -> {
            try {
                p.close();
            } catch (Exception ignored) {
                // 关机路径，忽略
            }
        });
        pools.clear();
    }

    // ==================== 库 / 表标识（纯函数，便于单测） ====================

    /** 元数据里不应暴露给用户的系统库 */
    private static final Set<String> SYSTEM_SCHEMAS = Set.of(
            "information_schema", "mysql", "oceanbase", "__recyclebin", "lbacsys", "oraauditor", "sys");

    /**
     * 是否为系统库（大小写不敏感）。
     *
     * <p>OceanBase 里租户名会出现在用户名（{@code reader@gray}），而库名在 gray 租户是小写、
     * 在 sys 租户是大写，所以比较前统一转小写。</p>
     */
    static boolean isSystemSchema(String schema) {
        return schema == null || SYSTEM_SCHEMAS.contains(schema.toLowerCase(Locale.ROOT));
    }

    /** 拼「库.表」限定名；已带库名或库名缺失时原样返回 */
    static String qualify(String database, String table) {
        if (table == null || table.isBlank()) {
            return null;
        }
        return table.contains(".") || database == null || database.isBlank()
                ? table
                : database + "." + table;
    }

    /** 解析逗号分隔的表标识（`库.表` 或裸表名），去空去重并转小写。控制器也用，故 public */
    public static Set<String> parseTableKeys(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String s : csv.split(",")) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) {
                set.add(t);
            }
        }
        return set;
    }

    /**
     * 表是否命中筛选集合。
     *
     * <p>两种写法都要认：用户/旧前端给的是裸表名，而新前端给的是 {@code 库.表}
     * （多库下裸名有歧义）。只认一种就会出现「明明填了表名却读到 0 张表」。</p>
     */
    static boolean matchesTableKey(Set<String> only, String database, String table) {
        if (only == null || only.isEmpty() || table == null) {
            return true;
        }
        return only.contains(table.toLowerCase(Locale.ROOT))
                || only.contains(qualify(database, table).toLowerCase(Locale.ROOT));
    }

    // ==================== 表结构 ====================

    /**
     * 读取指定库的表结构；结果按「数据源 + 库集合」缓存 10 分钟。
     *
     * @param databases 要读的库；空表示该数据源可见的全部业务库
     * @param only      只保留这些表（`库.表` 或裸表名，小写），为空表示全要
     */
    public SqlChatSchemaVO readSchema(SqlChatDatasource ds, List<String> databases, Set<String> only) {
        SqlChatSchemaVO full = readSchemaCached(ds, databases);
        if (only == null || only.isEmpty()) {
            return full;
        }
        SqlChatSchemaVO filtered = new SqlChatSchemaVO();
        filtered.setDatabaseName(full.getDatabaseName());
        filtered.setDatabases(full.getDatabases());
        for (SqlChatSchemaVO.Table t : full.getTables()) {
            if (matchesTableKey(only, t.getDatabase(), t.getName())) {
                filtered.getTables().add(t);
            }
        }
        return filtered;
    }

    /**
     * 清空该数据源的全部表结构缓存（各库集合的条目一起清），下次读库重建。
     */
    public void invalidateSchema(Long datasourceId) {
        if (datasourceId == null) {
            return;
        }
        String prefix = datasourceId + "|";
        schemaCache.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /**
     * 列出数据源下的业务库（排除系统库）。
     *
     * <p>一次 {@code information_schema.tables} 聚合搞定，避免逐库往返。
     * {@code table_rows} 在 OceanBase 上是准确的（已与真实 {@code COUNT(*)} 抽样比对）。</p>
     */
    public List<SqlChatDatabaseVO> listDatabases(SqlChatDatasource ds) {
        String sql = "SELECT table_schema AS s, COUNT(*) AS c, "
                + "SUM(CASE WHEN table_rows > 0 THEN 1 ELSE 0 END) AS d "
                + "FROM information_schema.tables GROUP BY table_schema ORDER BY table_schema";
        List<SqlChatDatabaseVO> out = new ArrayList<>();
        try (Connection conn = getPool(ds).getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString("s");
                if (isSystemSchema(name)) {
                    continue;
                }
                int withData = rs.getInt("d");
                out.add(new SqlChatDatabaseVO(name, rs.getInt("c"), withData, withData > 0));
            }
        } catch (SQLException e) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "读取数据库列表失败: " + e.getMessage());
        }
        return out;
    }

    private SqlChatSchemaVO readSchemaCached(SqlChatDatasource ds, List<String> databases) {
        List<String> wanted = resolveDatabases(ds, databases);
        // 缓存 key 必须带库集合：同一个数据源选不同库是完全不同的 schema
        String key = ds.getId() + "|" + String.join(",", wanted);
        CachedSchema cached = schemaCache.get(key);
        if (cached != null && System.currentTimeMillis() - cached.loadedAt() < SCHEMA_CACHE_TTL_MS) {
            return cached.schema();
        }
        SqlChatSchemaVO schema = loadSchemaFromDb(ds, wanted);
        schemaCache.put(key, new CachedSchema(schema, System.currentTimeMillis()));
        return schema;
    }

    /** 归一化库参数：空白则取该数据源可见的全部业务库（已定序，保证缓存 key 稳定） */
    private List<String> resolveDatabases(SqlChatDatasource ds, List<String> databases) {
        if (databases == null || databases.isEmpty()) {
            return listDatabases(ds).stream().map(SqlChatDatabaseVO::name).toList();
        }
        List<String> out = new ArrayList<>();
        for (String d : databases) {
            String t = d == null ? "" : d.trim();
            if (!t.isEmpty() && !isSystemSchema(t) && !out.contains(t)) {
                out.add(t);
            }
        }
        out.sort(String::compareTo);
        return out;
    }

    /**
     * 用 3 条 {@code information_schema} 查询读全量元数据。
     *
     * <p>为什么不再用 {@link DatabaseMetaData}：逐表 {@code getColumns} + {@code getPrimaryKeys}
     * 是 O(表数) 次往返（gray 296 张≈60s，im 2327 张要几分钟）。改成整库聚合查询后是常数次往返。</p>
     *
     * <p>注意：{@code character_maximum_length} 在 OceanBase 上返回的是字节长度（Oracle 语义），
     * 与旧路径的 {@code COLUMN_SIZE} 略有出入，仅影响 prompt 里展示的宽度，不影响选表与生成。</p>
     */
    private SqlChatSchemaVO loadSchemaFromDb(SqlChatDatasource ds, List<String> databases) {
        SqlChatSchemaVO vo = new SqlChatSchemaVO();
        vo.setDatabaseName(ds.getDatabaseName());
        vo.setDatabases(databases);
        if (databases.isEmpty()) {
            return vo;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(databases.size(), "?"));
        Map<String, SqlChatSchemaVO.Table> tableMap = new LinkedHashMap<>();
        try (Connection conn = getPool(ds).getConnection()) {

            // 1) 表清单 + 行数 + 注释
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT table_schema, table_name, table_rows, table_comment FROM information_schema.tables "
                            + "WHERE table_schema IN (" + placeholders + ") "
                            + "AND table_type IN ('BASE TABLE','VIEW') ORDER BY table_schema, table_name")) {
                bind(ps, databases);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        SqlChatSchemaVO.Table t = new SqlChatSchemaVO.Table();
                        t.setDatabase(rs.getString("table_schema"));
                        t.setName(rs.getString("table_name"));
                        t.setComment(blankToNull(rs.getString("table_comment")));
                        t.setHasData(rs.getLong("table_rows") > 0);
                        tableMap.put(qualify(t.getDatabase(), t.getName()), t);
                    }
                }
            }

            // 2) 主键（一次查全，避免逐表 getPrimaryKeys）
            Map<String, Set<String>> pkByTable = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT table_schema, table_name, column_name FROM information_schema.statistics "
                            + "WHERE index_name = 'PRIMARY' AND table_schema IN (" + placeholders + ")")) {
                bind(ps, databases);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        pkByTable.computeIfAbsent(
                                        qualify(rs.getString("table_schema"), rs.getString("table_name")),
                                        k -> new LinkedHashSet<>())
                                .add(rs.getString("column_name"));
                    }
                }
            }

            // 3) 列（按 ordinal_position，与 DDL 顺序一致）
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT table_schema, table_name, column_name, data_type, character_maximum_length, "
                            + "numeric_precision, numeric_scale, is_nullable FROM information_schema.columns "
                            + "WHERE table_schema IN (" + placeholders + ") "
                            + "ORDER BY table_schema, table_name, ordinal_position")) {
                bind(ps, databases);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        SqlChatSchemaVO.Table t =
                                tableMap.get(qualify(rs.getString("table_schema"), rs.getString("table_name")));
                        if (t == null) {
                            continue;
                        }
                        // OceanBase 这几列返回 BigInteger，必须按 Number 读，直接强转 Integer 会 ClassCastException
                        Number len = (Number) rs.getObject("character_maximum_length");
                        Number prec = (Number) rs.getObject("numeric_precision");
                        Number scale = (Number) rs.getObject("numeric_scale");
                        SqlChatSchemaVO.Column c = new SqlChatSchemaVO.Column();
                        c.setName(rs.getString("column_name"));
                        c.setType(buildColumnType(rs.getString("data_type"),
                                len != null ? len.intValue() : (prec == null ? 0 : prec.intValue()),
                                scale == null ? 0 : scale.intValue()));
                        c.setNullable(!"NO".equalsIgnoreCase(rs.getString("is_nullable")));
                        String key = qualify(t.getDatabase(), t.getName());
                        c.setIsPrimaryKey(pkByTable.getOrDefault(key, Set.of()).contains(c.getName()));
                        t.getColumns().add(c);
                    }
                }
            }
        } catch (SQLException e) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "读取表结构失败: " + e.getMessage());
        }
        vo.getTables().addAll(tableMap.values());
        log.info("ChatSQL 读取表结构完成: datasourceId={}, databases={}, tables={}",
                ds.getId(), databases, vo.getTables().size());
        return vo;
    }

    private void bind(PreparedStatement ps, List<String> databases) throws SQLException {
        for (int i = 0; i < databases.size(); i++) {
            ps.setString(i + 1, databases.get(i));
        }
    }

    /**
     * 拼出便于模型理解的类型串，如 {@code varchar(64)}、{@code decimal(10,2)}。
     */
    private String buildColumnType(String typeName, int size, int decimals) {
        String base = typeName == null ? "" : typeName.toLowerCase(Locale.ROOT);
        if (size <= 0 || base.contains("(")) {
            return base;
        }
        if (decimals > 0) {
            return base + "(" + size + "," + decimals + ")";
        }
        return base + "(" + size + ")";
    }

    // ==================== 执行取数 ====================

    /**
     * 执行只读 SQL 并取回结果集。
     *
     * <p>调用方必须先过 {@link SqlChatSqlValidator}。多读一行用于判断是否被截断。</p>
     *
     * @param maxRows 最大返回行数
     */
    public SqlChatExecuteVO execute(SqlChatDatasource ds, String sql, int maxRows) {
        int limit = maxRows <= 0 ? 500 : maxRows;
        SqlChatExecuteVO vo = new SqlChatExecuteVO();
        long start = System.currentTimeMillis();
        try (Connection conn = getPool(ds).getConnection();
             Statement st = conn.createStatement()) {
            st.setMaxRows(limit + 1);
            st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            try (ResultSet rs = st.executeQuery(sql)) {
                var meta = rs.getMetaData();
                int columnCount = meta.getColumnCount();
                for (int i = 1; i <= columnCount; i++) {
                    vo.getColumns().add(meta.getColumnLabel(i));
                }
                int count = 0;
                boolean truncated = false;
                while (rs.next()) {
                    if (count >= limit) {
                        truncated = true;
                        break;
                    }
                    List<Object> row = new ArrayList<>(columnCount);
                    for (int i = 1; i <= columnCount; i++) {
                        row.add(normalizeValue(rs.getObject(i)));
                    }
                    vo.getRows().add(row);
                    count++;
                }
                vo.setRowCount(count);
                vo.setTruncated(truncated);
            }
        } catch (SQLException e) {
            throw new BusinessException(ErrorCode.OPERATION_ERROR, "SQL 执行失败: " + e.getMessage());
        } finally {
            vo.setElapsedMs(System.currentTimeMillis() - start);
        }
        return vo;
    }

    /**
     * 归一化返回值，避免 Clob / Blob 直接进 JSON 导致序列化异常。
     */
    private Object normalizeValue(Object value) throws SQLException {
        if (value instanceof Clob clob) {
            long len = clob.length();
            return len > 4096 ? clob.getSubString(1, 4096) + "...(截断)" : clob.getSubString(1, (int) len);
        }
        if (value instanceof java.sql.Blob) {
            return "<binary>";
        }
        if (value instanceof byte[] bytes) {
            return "<binary " + bytes.length + " bytes>";
        }
        return value;
    }

    private String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
