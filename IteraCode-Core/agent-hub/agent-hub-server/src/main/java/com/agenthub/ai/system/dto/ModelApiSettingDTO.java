package com.agenthub.ai.system.dto;

import lombok.Data;

/**
 * 模型网络 API 配置保存请求（PUT /api/v1/system/model-api）
 *
 * <p>apiKey 为空表示保留已存 Key（前端重输才覆盖），避免每次保存都要求重输 Key。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Data
public class ModelApiSettingDTO {

    /** 模型 API 请求地址，如 https://api.deepseek.com 或 http://localhost:11434（兼容以 /v1 结尾） */
    private String baseUrl;

    /** API Key（留空 = 保留已存 Key；重输 = 覆盖） */
    private String apiKey;

    /** 是否启用：1 启用 0 停用（空则默认 1） */
    private Integer enabled;

    /** 备注 */
    private String remark;
}
