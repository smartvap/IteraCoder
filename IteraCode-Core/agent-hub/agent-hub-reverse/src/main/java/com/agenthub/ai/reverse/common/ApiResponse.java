package com.agenthub.ai.reverse.common;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 逆向模块通用响应体，字段结构（code/data/msg）与 agent-hub-server 的
 * {@code com.agenthub.ai.base.common.BaseResponse} 保持一致。
 * <p>解耦原因：BaseResponse 位于 agent-hub-server 内，独立模块不能反向依赖 server，
 * 故在本模块自建同构响应类；上层（server）可直接按相同字段适配，无需引入反向依赖。</p>
 *
 * @author niezhuangzhuang
 * 更新时间：2026-11-24
 */
@Data
@NoArgsConstructor
public class ApiResponse<T> implements Serializable {

    private int code;

    private T data;

    private String msg;

    public ApiResponse(int code, T data, String msg) {
        this.code = code;
        this.data = data;
        this.msg = msg;
    }

    public ApiResponse(int code, T data) {
        this(code, data, "");
    }
}
