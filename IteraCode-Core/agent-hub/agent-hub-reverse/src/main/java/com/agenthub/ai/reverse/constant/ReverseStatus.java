package com.agenthub.ai.reverse.constant;

/**
 * 逆向作业状态。
 * <p>状态迁移只允许在 {@code ReverseJobService} 内发生，避免多处改写导致状态错乱。</p>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
public enum ReverseStatus {

    /** 已入队，等待执行 */
    QUEUED,
    /** 执行中（stage 字段标识当前阶段） */
    RUNNING,
    /** 全部阶段完成 */
    DONE,
    /** 任一阶段失败或超时 */
    FAILED,
    /** 用户取消 */
    CANCELED;
}
