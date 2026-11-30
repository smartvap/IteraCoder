package com.agenthub.ai.sqlchat.vo;

/**
 * 数据源下的一个库（schema）。
 *
 * <p>{@code hasData} 是给前端「默认只勾有数据的库」用的：远程那个 OceanBase 租户里
 * {@code icdpub}(383 张) 与 {@code im}(2327 张) 都是只有表结构、没有任何数据的空壳，
 * 默认把它们的表结构注入 prompt 既浪费上下文又会让检索漂移。</p>
 *
 * @param name          库名（保留数据库返回的大小写，gray 租户小写 / sys 租户大写）
 * @param tableCount    表数
 * @param withDataCount 有数据的表数（{@code table_rows > 0}）
 * @param hasData       该库是否有数据（= withDataCount &gt; 0）
 * @author ChatSQL
 */
public record SqlChatDatabaseVO(String name, int tableCount, int withDataCount, boolean hasData) {
}
