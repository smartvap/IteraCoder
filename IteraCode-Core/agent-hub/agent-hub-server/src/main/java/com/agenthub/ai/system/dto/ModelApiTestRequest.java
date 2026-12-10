package com.agenthub.ai.system.dto;

import lombok.Data;

/**
 * 模型网络 API 连通性测试请求（POST /api/v1/system/model-api/test）
 *
 * <p>baseUrl / apiKey 均可选：传入则用传入值测试（保存前先试），不传则用已存配置。</p>
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Data
public class ModelApiTestRequest {

    /** 模型 API 请求地址（可选，空则用已存配置） */
    private String baseUrl;

    /** API Key（可选，空则用已存配置；不写日志） */
    private String apiKey;
}
