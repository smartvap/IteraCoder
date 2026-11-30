package com.agenthub.ai.sqlchat.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * ChatSQL 数据源表结构（Schema）响应体。
 *
 * <p>数据结构与前端 {@code AgentHub/src/api/SqlChatApi.ts} 的 {@code DatabaseSchema} 对齐：
 * {@code { databaseName, tables: [{ name, comment, columns: [{ name, type, nullable, comment, isPrimaryKey }] }] }}</p>
 *
 * @author ChatSQL
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SqlChatSchemaVO {

    /** 库名 */
    private String databaseName;

    /** 表列表 */
    private List<Table> tables = new ArrayList<>();

    /** 本次读取覆盖的库（多库注入时用于渲染 `库.表`） */
    private List<String> databases = new ArrayList<>();

    /**
     * 单张表的元信息。
     */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Table {

        /** 表名 */
        private String name;

        /** 所属库 */
        private String database;

        /** 是否已有数据（table_rows &gt; 0），用于选表时优先有数据的表 */
        private Boolean hasData;

        /** 表注释 */
        private String comment;

        /** 字段列表（按 DDL 顺序） */
        private List<Column> columns = new ArrayList<>();
    }

    /**
     * 单个字段的元信息。
     */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Column {

        /** 字段名 */
        private String name;

        /** 字段类型（含长度，如 varchar(64)） */
        private String type;

        /** 是否可空 */
        private Boolean nullable;

        /** 字段注释 */
        private String comment;

        /** 是否主键 */
        private Boolean isPrimaryKey;
    }
}
