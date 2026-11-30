package com.agenthub.ai.sqlchat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * ChatSQL 数据源配置实体。
 *
 * <p>对应表 {@code sqlchat_datasource}，由 {@code SqlChatSchemaInitializer} 在启动时自动创建，
 * 不依赖 {@code base.config.DatabaseInitializer}（避免修改既有类）。</p>
 *
 * <p>字段映射：驼峰 ↔ 下划线（如 {@code databaseName} ↔ {@code database_name}）。</p>
 *
 * @author ChatSQL
 */
@Data
@TableName("sqlchat_datasource")
public class SqlChatDatasource {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 数据源展示名称，唯一（如「生产营业库」） */
    private String name;

    /** 数据源类型：MYSQL / OCEANBASE / ORACLE / POSTGRESQL / SQLSERVER / DM / KINGBASE */
    private String type;

    /** 主机地址 */
    private String host;

    /** 端口 */
    private Integer port;

    /** 库名（MySQL 的 catalog，Oracle 的 service name） */
    private String databaseName;

    /** schema 名，Oracle / PostgreSQL 使用，可空 */
    private String schemaName;

    /** 登录用户名 */
    private String username;

    /**
     * 密码密文（AES/Base64）。
     * <p>不对外返回，见 {@code SqlChatDatasourceVO}。</p>
     */
    private String passwordCipher;

    /** 附加 JDBC 参数，如 {@code useSSL=false&serverTimezone=Asia/Shanghai}（不含前导 ?） */
    private String extraParams;

    /** 是否启用：1 启用，0 停用 */
    private Integer enabled;

    /** 创建时间 */
    private Date createTime;

    /** 更新时间 */
    private Date updateTime;
}
