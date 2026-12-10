package com.agenthub.ai.reverse.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 逆向工程模块配置（前缀 {@code agenthub.reverse}）。
 * <p>重要：{@link Sandbox#memoryMb} 与 workflow 代码生成沙箱的 512MB 默认值完全解耦，
 * 逆向解析 18 万级源码文件需要 3GB 左右内存，禁止继承 workflow 的默认值。</p>
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@Data
@Component
@ConfigurationProperties(prefix = "agenthub.reverse")
public class ReverseProperties {

    /** 总开关；关闭时控制器不注册、表初始化跳过 */
    private boolean enabled = true;

    /** 沙箱镜像名 */
    private String imageName = "agent-hub/reverse:latest";

    /**
     * 作业工作区根目录（逆向副产物：解包/反编译源码/索引 JSON/结构图 HTML/pipeline.log）。
     * <p>【2026-12-10】空 = 默认运行期数据根 {@code {user.home}/.agent-hub/reverse}：
     * 项目/镜像目录只放代码与工具（vendor/reverse-pipeline），产物一律落外部数据目录，
     * 避免部署服务器把反编译产物写进项目目录；Windows 开发机与容器（/root/.agent-hub/reverse）
     * 同一套默认值。需要换盘时用配置项/环境变量 AGENTHUB_REVERSE_WORK_ROOT 覆盖。</p>
     * <p>用代码兜底而不是 yml 里写 {@code ${user.home}/...}：配置文件里的占位符在
     * {@code @ConfigurationProperties} 绑定阶段不会被解析，会留着字面量。</p>
     */
    private String workRoot = "";

    /** 空则回退到 {@code {user.home}/.agent-hub/reverse}（覆盖 Lombok 生成的 getter） */
    public String getWorkRoot() {
        return (workRoot == null || workRoot.isBlank())
                ? System.getProperty("user.home") + "/.agent-hub/reverse"
                : workRoot;
    }

    /**
     * 【停用 2026-11-24】允许读取的部署包根目录白名单（原 realpath 后校验）。
     * 决策背景：用户是系统所有者，本地部署内部使用，明确拍板去掉白名单限制（2026-11-24），
     * browse/create 已不再校验该配置；原设计目的是防越权扫描/目录穿越，
     * 字段保留仅为兼容既有 yml 配置与便于回溯，当前无业务读取方。
     */
    private List<String> allowedSourceRoots = new ArrayList<>();

    /** 同时运行的作业数上限 */
    private int maxConcurrentJobs = 1;

    /**
     * 【新增 2026-11-24】单条作业最大包数（agenthub.reverse.batch-size，默认 20）。
     * 功能：目录下包文件数或勾选文件数超过该值时，create 自动拆分为多条作业分批逆向。
     * 原代码：无此配置（此前一次作业只对应一个来源路径，无分批概念）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    private int batchSize = 20;

    /**
     * 【新增 2026-11-30】B-04 Runner：作业创建后自动提交流水线执行
     * （agenthub.reverse.auto-run，默认 true；false 时保持旧"仅入库排队"行为）。
     * 原代码：无此配置（B-04 接入前创建作业仅入库）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    private boolean autoRun = true;

    /**
     * 【新增 2026-11-30】单阶段超时（分钟，agenthub.reverse.stage-timeout-minutes，默认 60）。
     * 功能：看门狗按 run_pipeline.py 输出的 [STAGE] 行跟踪当前阶段，单阶段超过该时长
     * 销毁进程树并置 FAILED。
     * 原代码：无此配置（B-04 接入前无本地进程执行）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    private int stageTimeoutMinutes = 60;

    /**
     * 【改造 2026-12-01】流水线统一入口脚本路径（agenthub.reverse.pipeline-script）。
     * 功能：留空（默认）= 使用项目内置 vendor 工具（{user.dir}/vendor/reverse-pipeline/run_pipeline.py，
     * 工具集自包含反编译 jar 与 RENDER 模板，部署后开箱即用无需本地配置）；
     * 非空 = 自定义工具目录/脚本路径，覆盖默认内置工具（绝对路径直接使用，
     * 相对路径基于后端工作目录 user.dir 解析）。
     * 原代码：private String pipelineScript = "";（默认空串，Runner 遇空直接抛
     * IllegalStateException 要求手配绝对路径）；问题：工具在项目外
     * （D:\work\CRM\reverse-crm\tools），部署后开箱不可用。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01（原 2026-11-30 新增）
     */
    private String pipelineScript = "";

    /**
     * 【新增 2026-11-30】python 可执行文件（agenthub.reverse.python-executable，默认 PATH 中的 python）。
     * 原代码：无此配置。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    private String pythonExecutable = "python";

    /** 磁盘水位：低于该值拒绝新作业（GB） */
    private int minFreeDiskGb = 10;

    private Sandbox sandbox = new Sandbox();
    private Timeouts timeout = new Timeouts();
    private Artifact artifact = new Artifact();
    private Slim slim = new Slim();

    /** 沙箱资源（逆向专用，勿与 workflow 混用） */
    @Data
    public static class Sandbox {
        private int memoryMb = 3072;
        private double cpuLimit = 2.0;
        /** 反编译不需要外网 */
        private boolean networkEnabled = false;
    }

    /** 各阶段超时（秒） */
    @Data
    public static class Timeouts {
        private int extracting = 600;
        private int decompiling = 5400;
        private int indexing = 1800;
        private int graphing = 600;
        private int validating = 600;
        private int rendering = 1200;
    }

    /** 产物策略 */
    @Data
    public static class Artifact {
        private int retainDays = 7;
        private boolean ossEnabled = false;
        private String ossBucket = "";
        /** 类数不超过该值时内联源码（体积换便利） */
        private int inlineSourceMaxClasses = 300;
    }

    /** 精简演示版（每包 N 类，包全保留） */
    @Data
    public static class Slim {
        /** 0 表示默认不生成 */
        private int perPackage = 0;
        private int cap = 60;
    }
}
