package com.agenthub.ai.reverse.constant;

/**
 * 逆向流水线阶段（严格线性，供进度展示与超时配置使用）。
 * <p>与容器内脚本的对应关系：</p>
 * <pre>
 * EXTRACTING   -> survey.py
 * DECOMPILING  -> reverse.py（CFR 主 / jadx 兜底，SHA256 去重）
 * INDEXING     -> build_index.py + build_kg_all.py + build_view.py
 * GRAPHING     -> 视图裁剪与计数（与 INDEXING 同批产物，独立阶段便于出回执）
 * VALIDATING   -> validate_kg.py（10 项结构化检查，未 PASS 不出图）
 * RENDERING    -> make_kg_archify.py / make_kg_tree.py / embed_src / inline_vendor
 * </pre>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
public enum ReverseStage {

    EXTRACTING("勘察部署包", 0),
    DECOMPILING("解包与反编译", 15),
    INDEXING("解析建索引", 55),
    GRAPHING("构建依赖图", 75),
    VALIDATING("结构化校验", 85),
    RENDERING("生成结构图", 92);

    private final String label;
    /** 进入该阶段时的进度百分比（仅用于单调递增的粗粒度进度） */
    private final int baseProgress;

    ReverseStage(String label, int baseProgress) {
        this.label = label;
        this.baseProgress = baseProgress;
    }

    public String getLabel() {
        return label;
    }

    public int getBaseProgress() {
        return baseProgress;
    }

    /** 阶段序号，从 1 开始；用于展示"第 N/6 阶段" */
    public int getOrder() {
        return ordinal() + 1;
    }
}
