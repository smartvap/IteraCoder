package com.agenthub.ai.reverse.constant;

/**
 * 逆向产物类型。
 * <p>体积策略：全量图（&gt;300 类）默认不内联源码；单模块/演示版可内联源码。</p>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
public enum ArtifactKind {

    /** 深色交互结构图（需同目录 vendor，供站内预览用） */
    HTML_ARCHIFY,
    /** 浅色交互结构图（同上） */
    HTML_TREE,
    /** 单文件结构图（cytoscape 已内联，可直接拷走） */
    HTML_STANDALONE,
    /** 裁剪视图数据（前端/Agent 用） */
    JSON_VIEW,
    /** 全量索引（体积大，只登记 sha256） */
    JSON_INDEX,
    /** 结构化校验回执 */
    RECEIPT,
    /** 预览截图 */
    PREVIEW_PNG;

    /** 是否属于可直接下发的单文件 HTML */
    public boolean isStandaloneHtml() {
        return this == HTML_STANDALONE;
    }

    /** 是否允许 iframe 在线预览 */
    public boolean isPreviewable() {
        return this == HTML_STANDALONE || this == HTML_ARCHIFY || this == HTML_TREE || this == PREVIEW_PNG;
    }
}
