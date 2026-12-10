package com.agenthub.ai.reverse.common;

/**
 * 【新增 2026-12-01】源码查看/下载业务拒绝异常：携带明确业务错误码
 * （400 参数缺失 / 403 路径越界 / 404 文件或目录不存在 / 415 类型不支持），
 * 由 ReverseJobController 的 @ExceptionHandler 统一转为 ApiResponse{code,msg} 返回。
 * 新增原因：源码查看涉及文件路径读取（../ 逃逸风险），拒绝时不能走未捕获 500
 * （泄露堆栈/绝对路径），须返回受控错误码与干净信息。
 * 原代码：无此异常（此前无源码查看/下载功能）。
 * @author niezhuangzhuang
 * 更新时间 2026-12-01
 */
public class SourceAccessException extends RuntimeException {

    /** 业务错误码（非 HTTP 状态码，HTTP 保持 200，前端按 code 判断） */
    private final int code;

    public SourceAccessException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
