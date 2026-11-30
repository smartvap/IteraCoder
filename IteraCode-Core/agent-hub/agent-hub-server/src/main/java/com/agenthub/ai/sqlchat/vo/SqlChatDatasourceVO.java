package com.agenthub.ai.sqlchat.vo;

import lombok.Data;

import java.util.Date;

/**
 * ChatSQL 数据源响应体。
 *
 * <p>刻意不包含密码字段——密码只写不读。</p>
 *
 * @author ChatSQL
 */
@Data
public class SqlChatDatasourceVO {

    /** 主键 */
    private Long id;

    /** 展示名称 */
    private String name;

    /** 数据源类型 */
    private String type;

    /** 主机地址 */
    private String host;

    /** 端口 */
    private Integer port;

    /** 库名 */
    private String databaseName;

    /** schema 名 */
    private String schemaName;

    /** 登录用户名 */
    private String username;

    /** 附加 JDBC 参数 */
    private String extraParams;

    /** 是否启用 */
    private Boolean enabled;

    /** 创建时间 */
    private Date createdAt;
}
