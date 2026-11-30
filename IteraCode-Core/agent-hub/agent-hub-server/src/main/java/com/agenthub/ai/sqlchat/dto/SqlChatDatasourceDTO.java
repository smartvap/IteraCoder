package com.agenthub.ai.sqlchat.dto;

import lombok.Data;

/**
 * ChatSQL 数据源新增 / 修改请求体。
 *
 * <p>{@code password} 只写不读：新增时必填，修改时留空表示保持原密码不变。</p>
 *
 * @author ChatSQL
 */
@Data
public class SqlChatDatasourceDTO {

    /** 数据源展示名称 */
    private String name;

    /** 数据源类型，见 {@code SqlChatDatasource#type} */
    private String type;

    /** 主机地址 */
    private String host;

    /** 端口 */
    private Integer port;

    /** 库名 */
    private String databaseName;

    /** schema 名，可空 */
    private String schemaName;

    /** 登录用户名 */
    private String username;

    /** 明文密码；修改时留空表示不修改 */
    private String password;

    /** 附加 JDBC 参数，不含前导 ? */
    private String extraParams;

    /** 是否启用 */
    private Boolean enabled;
}
