package com.agenthub.ai.reverse.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * 创建逆向作业请求体。
 * <p>options 为预留给流水线 Runner（B-04）的执行参数，当前仅接收不落库。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Data
@NoArgsConstructor
public class JobCreateRequest {

    /** 作业名（空则取来源路径文件名） */
    private String name;

    /** 来源类型 TAR/ZIP/DIR（空则按路径形态推断） */
    private String sourceType;

    /** 部署包路径（【改造 2026-11-24】白名单已停用，仅校验路径存在，目录或文件均可） */
    private String sourcePath;

    /**
     * 【新增 2026-11-24】选中包文件绝对路径列表（前端浏览选择器勾选文件时传入）。
     * 功能：非空=只逆向选中的包（超 batch-size 自动拆多条作业）；空/null=整目录逆向。
     * 原代码：无此字段（此前只支持整目录/单包路径）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    private List<String> packages;

    /** 用户对扫描该来源的授权确认，必须为 true */
    private Boolean authorized;

    /**
     * 【新增 2026-11-30】是否在流水线入库后执行 LLM 模块编排分析（默认 false）。
     * 功能：true 时 Runner 在 DONE 前调 ReverseAnalysisService.analyze 写 tb_reverse_module，
     * 供问答 Agent 的 reverse_module_analysis 工具回答「系统分几个模块/各模块职责」。
     * 原代码：无此字段（B-04 Runner 接入前无 LLM 分析能力）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    private Boolean llmAnalyze;

    /** 预留给流水线 Runner（B-04）的执行参数，当前仅接收不落库 */
    private Map<String, Object> options;
}
