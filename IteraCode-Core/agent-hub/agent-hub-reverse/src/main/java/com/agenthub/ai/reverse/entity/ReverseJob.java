package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 逆向作业主表。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@TableName("tb_reverse_job")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseJob {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 作业号：RV + yyyyMMddHHmmss + 3 位序号 */
    private String jobNo;

    private String name;

    /** TAR / ZIP / DIR */
    private String sourceType;

    /** 部署包路径（【改造 2026-11-24】白名单已停用，仅校验路径存在） */
    private String sourcePath;

    /**
     * 【新增 2026-11-24】选中包文件列表（JSON 数组字符串，如 ["D:/upload/a.jar","D:/upload/b.war"]）。
     * 功能：记录本作业只逆向哪些包；null=整目录/单包逆向（兼容既有数据语义）。
     * 原代码：无此字段（分批与勾选文件能力引入前，作业只按 sourcePath 整体处理）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    private String sourcePackages;

    /**
     * 【新增 2026-11-30】是否在流水线入库后执行 LLM 模块编排分析（写 tb_reverse_module）。
     * 原代码：无此字段（B-04 Runner 接入前无 LLM 分析能力）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    private Boolean llmAnalyze;

    /** QUEUED / RUNNING / DONE / FAILED / CANCELED */
    private String status;

    /** 当前阶段，见 ReverseStage */
    private String stage;

    /** 0~100 */
    private Integer progress;

    private Integer packageCount;
    private Integer unitCount;
    private Integer classCount;
    private Integer methodCount;
    private Integer edgeCount;

    /** 运行中的容器 id，用于取消与孤儿清理 */
    private String containerId;

    /** 作业工作目录（绝对路径） */
    private String workDir;

    private String errorMsg;

    private Long createdBy;

    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
