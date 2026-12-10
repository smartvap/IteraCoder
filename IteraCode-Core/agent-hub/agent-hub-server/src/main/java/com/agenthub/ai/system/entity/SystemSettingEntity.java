package com.agenthub.ai.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 系统设置-模型网络 API 配置实体（tb_system_setting，单行配置 id=1）
 *
 * <p>存模型网络 API 的请求地址 / API Key / 启用状态 / 备注；
 * api_key 不写日志、接口回显脱敏（见 ModelApiSettingService）。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Data
@TableName("tb_system_setting")
public class SystemSettingEntity {

    /** 固定为 1（单行配置） */
    @TableId(type = IdType.INPUT)
    private Long id;

    /** 模型 API 请求地址，如 https://api.deepseek.com 或 http://localhost:11434 */
    private String baseUrl;

    /** API Key（接口回显脱敏，不写日志） */
    private String apiKey;

    /** 是否启用：1 启用 0 停用 */
    private Integer enabled;

    /** 备注 */
    private String remark;

    /** 最后修改人 */
    private Long updatedBy;

    /** 更新时间 */
    private Date updateTime;
}
