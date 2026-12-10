package com.agenthub.ai.system.vo;

import lombok.Data;

/**
 * 模型网络 API 连通性测试结果 VO（POST /api/v1/system/model-api/test）
 *
 * @author niezhuangzhuang
 * 更新时间: 2026-12-08
 */
@Data
public class ModelApiTestResultVO {

    /** 是否连通成功 */
    private Boolean success;

    /** 延迟（毫秒） */
    private Long latencyMs;

    /** 发现的模型数量（成功时） */
    private Integer modelCount;

    /** 结果说明（成功/失败原因，失败时含错误分类） */
    private String message;

    /** 失败分类：TIMEOUT / AUTH_FAILED / NETWORK_ERROR / HTTP_ERROR / PARSE_ERROR（成功为空） */
    private String errorType;
}
