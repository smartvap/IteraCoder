package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 产物登记：每个文件必须登记 sha256，下载时校验，保证"下载的与他看到的一致"。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@TableName("tb_reverse_artifact")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReverseArtifact {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long jobId;

    /** 见 ArtifactKind */
    private String kind;

    /** 本地绝对路径或 OSS 对象 key */
    private String path;

    /** LOCAL / OSS */
    private String storage;

    private String sha256;

    private Long bytes;

    /**
     * 【新增 2026-12-01】是否允许 iframe 在线预览（按 kind 计算，不入库）。
     * 原代码：实体无此字段，GET /jobs/{id}/artifacts 响应缺 previewable，
     * 问题：前端 ReverseGraphView 按 artifacts.filter(a => a.previewable) 过滤可预览产物，
     *       字段恒缺失导致结构图页恒显示「暂无可预览的结构图」（作业 31 实测
     *       HTML_STANDALONE 产物存在却无法预览）。现由 ReverseJobService.artifacts()
     *       按 {@link ArtifactKind#isPreviewable()} 回填。
     * 更新时间 2026-12-01
     */
    @TableField(exist = false)
    private Boolean previewable;
}
