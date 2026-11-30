package com.agenthub.ai.sqlchat.service;

import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ChatSQL 只读 SQL 校验器。
 *
 * <p>这是安全边界：模型生成的 SQL 在交给用户执行前必须先过这里（前端还会再弹一次确认）。</p>
 *
 * <p>三道检查，任一不通过即拒绝：</p>
 * <ol>
 *   <li><b>单语句</b>——去掉字符串/注释后按 {@code ;} 切分，非空片段只能有 1 个（阻断 {@code SELECT 1; DROP ...}）；</li>
 *   <li><b>语法树类型</b>——JSqlParser 解析成功时必须是 {@link Select}；</li>
 *   <li><b>关键字黑名单</b>——任一路径都会执行，覆盖解析失败（方言不兼容）时的兜底。</li>
 * </ol>
 *
 * <p>解析失败不算失败：Oracle / OceanBase 的方言写法可能超出 JSqlParser 支持范围，
 * 此时降级为「黑名单 + 单语句」判定，并把 {@code parsed=false} 回传给上层，用于下调置信度并给出 warning。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Component
public class SqlChatSqlValidator {

    /** 写操作与危险语句关键字（去字面量/注释后按词边界匹配） */
    private static final List<String> FORBIDDEN_KEYWORDS = List.of(
            "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "TRUNCATE", "CREATE", "RENAME",
            "GRANT", "REVOKE", "MERGE", "UPSERT", "REPLACE", "CALL", "EXEC", "EXECUTE",
            "LOAD", "LOCK", "UNLOCK", "SET", "USE", "COMMIT", "ROLLBACK", "SAVEPOINT",
            "ATTACH", "PRAGMA", "VACUUM", "ANALYZE", "INTO", "OUTFILE", "DUMPFILE"
    );

    private static final Pattern FORBIDDEN_PATTERN = buildForbiddenPattern();

    /** 合法的只读起始关键字 */
    private static final Pattern READONLY_START = Pattern.compile("^\\s*(SELECT|WITH)\\b", Pattern.CASE_INSENSITIVE);

    /**
     * SQL 长度上限（字符）。
     *
     * <p>为什么需要：小模型在 temperature 偏高时会「输出退化」——把同一个片段无限重复下去，
     * 实测 `qwen35-9b` 把 `SELECT TABLE_NAME, TABLE_ROWS FROM (` 重复成 73KB 才被 max-tokens 截断。
     * 这种串一定不成句（截断在括号中间），既不该拿去执行，也不该占满上下文。</p>
     *
     * <p>取值 8000：单条真正的 NL2SQL 结果一般 &lt;2KB，即使带大 IN 列表也远低于此。</p>
     */
    public static final int MAX_SQL_CHARS = 8000;

    /**
     * 校验结果。
     *
     * @param readOnly   是否通过只读校验
     * @param parsed     是否被 JSqlParser 成功解析（false 表示走了降级判定）
     * @param reason     不通过原因 / 降级说明；通过且正常解析时为 null
     * @param tables     SQL 引用的表名（小写、去限定符、去重）
     */
    public record Result(boolean readOnly, boolean parsed, String reason, Set<String> tables) {

        /** 构造一个「通过」结果 */
        public static Result pass(boolean parsed, String reason, Set<String> tables) {
            return new Result(true, parsed, reason, tables);
        }

        /** 构造一个「拒绝」结果 */
        public static Result reject(String reason) {
            return new Result(false, true, reason, Set.of());
        }
    }

    /**
     * 校验 SQL 是否为单条只读查询。
     *
     * @param sql 模型生成的 SQL
     * @return 校验结果
     */
    public Result validate(String sql) {
        if (sql == null || sql.isBlank()) {
            return Result.reject("SQL 为空");
        }

        // 0) 长度：退化的重复输出一定远超正常单条查询，先挡在最前面
        if (sql.length() > MAX_SQL_CHARS) {
            return Result.reject("SQL 过长（" + sql.length() + " 字符，上限 " + MAX_SQL_CHARS
                    + "），疑似模型输出退化（重复循环）");
        }

        String stripped = stripLiteralsAndComments(sql);

        // 1) 单语句
        List<String> statements = splitStatements(stripped);
        if (statements.isEmpty()) {
            return Result.reject("未解析到有效 SQL 语句");
        }
        if (statements.size() > 1) {
            return Result.reject("只允许执行单条 SQL，检测到 " + statements.size() + " 条");
        }

        // 2) 起始关键字（解析失败也生效）
        if (!READONLY_START.matcher(stripped).find()) {
            return Result.reject("只允许 SELECT / WITH 查询");
        }

        // 3) 关键字黑名单（解析失败也生效，双保险）
        Matcher fm = FORBIDDEN_PATTERN.matcher(stripped);
        if (fm.find()) {
            return Result.reject("SQL 含禁止关键字: " + fm.group(1).toUpperCase(Locale.ROOT));
        }

        // 4) JSqlParser 语法树类型 + 表名提取
        Statement stmt = null;
        try {
            stmt = CCJSqlParserUtil.parse(sql);
        } catch (Exception e) {
            log.debug("ChatSQL SQL 解析失败，降级为黑名单校验: {}", e.getMessage());
        }
        if (stmt != null && !(stmt instanceof Select)) {
            return Result.reject("只允许 SELECT / WITH 查询，实际是 " + stmt.getClass().getSimpleName());
        }

        Set<String> tables = extractTables(sql);
        if (stmt == null) {
            return Result.pass(false, "该 SQL 超出本地语法解析能力，已按关键字规则校验，请人工复核", tables);
        }
        return Result.pass(true, null, tables);
    }

    /**
     * 提取 SQL 引用的表名，统一小写并去掉 schema 前缀。
     */
    public Set<String> extractTables(String sql) {
        Set<String> result = new LinkedHashSet<>();
        Set<String> raw;
        try {
            raw = TablesNamesFinder.findTables(sql);
        } catch (Exception e) {
            return result;
        }
        if (raw == null) {
            return result;
        }
        for (String t : raw) {
            if (t == null || t.isBlank()) {
                continue;
            }
            String name = t.trim().replace("`", "").replace("\"", "").replace("[", "").replace("]", "");
            int dot = name.lastIndexOf('.');
            if (dot >= 0) {
                name = name.substring(dot + 1);
            }
            if (!name.isBlank()) {
                result.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }

    /**
     * 按 {@code ;} 切分为非空语句片段。
     * <p>入参必须已去掉字符串字面量与注释，否则分号会把字面量切开。</p>
     */
    private List<String> splitStatements(String strippedSql) {
        List<String> result = new ArrayList<>();
        for (String part : strippedSql.split(";")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    /**
     * 去掉字符串字面量、引号标识符与注释，保留其余原文。
     *
     * <p>之所以要去掉字面量：{@code SELECT 'delete from x'} 里的关键字不应触发误报。
     * 保留反引号/双引号包裹的标识符内容（表名可能是保留字）。</p>
     */
    static String stripLiteralsAndComments(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);

            // 行注释：-- 或 #
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '#') {
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            // 块注释 /* ... */
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(i + 2, n);
                out.append(' ');
                continue;
            }
            // 单引号字符串字面量（'' 为转义），内部一律抹掉
            if (c == '\'') {
                i++;
                while (i < n) {
                    if (sql.charAt(i) == '\'' ) {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    if (sql.charAt(i) == '\\' && i + 1 < n) {
                        i += 2;
                        continue;
                    }
                    i++;
                }
                out.append("''");
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /**
     * 构造黑名单正则：{@code \b(INSERT|UPDATE|...)\b}。
     * <p>用词边界而非子串匹配，避免 {@code update_time} 这类列名误判（下划线属于 \w）。</p>
     */
    private static Pattern buildForbiddenPattern() {
        String joined = String.join("|", FORBIDDEN_KEYWORDS);
        return Pattern.compile("\\b(" + joined + ")\\b", Pattern.CASE_INSENSITIVE);
    }
}
