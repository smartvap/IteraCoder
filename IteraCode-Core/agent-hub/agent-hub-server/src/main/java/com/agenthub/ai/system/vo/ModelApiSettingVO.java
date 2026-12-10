package com.agenthub.ai.system.vo;

import lombok.Data;

import java.util.Date;

/**
 * 模型网络 API 配置回显 VO（GET/PUT /api/v1/system/model-api）
 *
 * <p>apiKey 安全：不回传完整 Key，只回「是否已配置 + 末 4 位」。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Data
public class ModelApiSettingVO {

    /** 模型 API 请求地址 */
    private String baseUrl;

    /** 是否已配置 API Key */
    private Boolean apiKeyConfigured;

    /** 已配置 Key 的末 4 位（未配置为空） */
    private String apiKeyTail;

    /** 是否启用：1 启用 0 停用 */
    private Integer enabled;

    /** 备注 */
    private String remark;

    /** 更新时间 */
    private Date updateTime;
}
