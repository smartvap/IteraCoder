package com.agenthub.ai.reverse.service;

import com.agenthub.ai.reverse.agent.ReverseAnalysisService;
import com.agenthub.ai.reverse.config.ReverseProperties;
import com.agenthub.ai.reverse.constant.ArtifactKind;
import com.agenthub.ai.reverse.constant.ReverseStage;
import com.agenthub.ai.reverse.constant.ReverseStatus;
import com.agenthub.ai.reverse.entity.ReverseArtifact;
import com.agenthub.ai.reverse.entity.ReverseClassEdge;
import com.agenthub.ai.reverse.entity.ReverseClassInfo;
import com.agenthub.ai.reverse.entity.ReverseJob;
import com.agenthub.ai.reverse.entity.ReverseModule;
import com.agenthub.ai.reverse.entity.ReverseReceipt;
import com.agenthub.ai.reverse.entity.ReverseUnit;
import com.agenthub.ai.reverse.mapper.ReverseArtifactMapper;
import com.agenthub.ai.reverse.mapper.ReverseClassEdgeMapper;
import com.agenthub.ai.reverse.mapper.ReverseClassMapper;
import com.agenthub.ai.reverse.mapper.ReverseJobMapper;
import com.agenthub.ai.reverse.mapper.ReverseModuleMapper;
import com.agenthub.ai.reverse.mapper.ReverseReceiptMapper;
import com.agenthub.ai.reverse.mapper.ReverseUnitMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.toolkit.Db;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.CodeSource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 逆向流水线 Runner（B-04）：作业创建后自动异步执行 run_pipeline.py，
 * 并把结果（agenthub-import.json）入库。
 *
 * <p>执行模型：单线程队列（{@link Executors#newSingleThreadExecutor}）。为什么单线程：
 * 反编译是重资源操作（CFR/jadx 峰值内存 3GB 左右，见 ReverseProperties.Sandbox 注释），
 * 并行多作业会互相挤爆内存，{@code max-concurrent-jobs} 语义即串行排队。</p>
 *
 * <p>状态机：QUEUED → RUNNING（记 started_at/work_dir）→ 按 run_pipeline.py 输出的
 * [EXTRACT]/[DECOMPILE]/[INDEX]/[EMIT]/[RENDER] 阶段行推进 {@link ReverseStage}
 * （EXTRACTING/DECOMPILING/INDEXING/GRAPHING/RENDERING，每阶段完成写一条 receipt）→
 * 读 agenthub-import.json 批量入库 unit/class/edge → DONE（progress=100）。
 * 【更新 2026-12-01】VALIDATING 回执由 Runner 调 python 前校验源路径后写入
 * （原注释"VALIDATING 阶段 run_pipeline.py 不涉及，不写对应回执"导致详情页
 * 「结构化校验」阶段一直显示未开始，六阶段时间线不完整）。</p>
 *
     * <p>取消：{@link #destroyProcess(Long)} 销毁进程树（python 及其 CFR/jadx 子进程）；
 * 超时：看门狗按 {@code agenthub.reverse.stage-timeout-minutes} 检查当前阶段耗时，
 * 超时销毁进程并置 FAILED；重启恢复：本地进程随宿主消失无法续跑，
 * 启动时把遗留 RUNNING 作业统一置 FAILED（见 {@link #recoverOnStartup()}）。</p>
 *
 * <p>重跑幂等：执行前清掉该作业上次的 receipt/artifact/unit/class/edge/module 派生数据。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-12-01（新增 RENDER 阶段映射与 HTML_STANDALONE 结构图产物挂载）
 */
@Slf4j
@Component
public class ReversePipelineRunner {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** run_pipeline.py 进度行前缀：[STAGE] xxx */
    private static final Pattern STAGE_LINE = Pattern.compile("^\\[(\\w+)\\]");

    /** 阶段汇总行里的耗时：(12.3s) */
    private static final Pattern SECONDS = Pattern.compile("\\((\\d+(?:\\.\\d+)?)s\\)");

    /** 【新增 2026-12-01】[RENDER] 汇总行里的类边数：classEdges=123（回执 detail 用） */
    private static final Pattern CLASS_EDGES = Pattern.compile("classEdges=(\\d+)");

    /**
     * python 阶段 → ReverseStage 映射（保持执行顺序）。
     * run_pipeline.py 的 EMIT 产出类/边数据（即依赖图数据），映射到 GRAPHING；
     * 【新增 2026-12-01】RENDER 产出结构图单文件 HTML（&lt;work&gt;/reverse-graph.html），
     * 映射到 RENDERING；VALIDATING 由 Runner 调 python 前自行校验源路径并写回执
     * （【更新 2026-12-01】原注释"VALIDATING 该脚本不涉及"导致该阶段从不写回执，
     * 详情页「结构化校验」一直显示未开始）。
     */
    private static final Map<String, ReverseStage> PY_STAGES = new LinkedHashMap<>();

    static {
        PY_STAGES.put("EXTRACT", ReverseStage.EXTRACTING);
        PY_STAGES.put("DECOMPILE", ReverseStage.DECOMPILING);
        PY_STAGES.put("INDEX", ReverseStage.INDEXING);
        PY_STAGES.put("EMIT", ReverseStage.GRAPHING);
        PY_STAGES.put("RENDER", ReverseStage.RENDERING);
    }

    private final ReverseJobMapper jobMapper;
    private final ReverseUnitMapper unitMapper;
    private final ReverseClassMapper classMapper;
    private final ReverseClassEdgeMapper edgeMapper;
    private final ReverseReceiptMapper receiptMapper;
    private final ReverseArtifactMapper artifactMapper;
    private final ReverseModuleMapper moduleMapper;
    private final ReverseProperties properties;
    private final ReverseAnalysisService analysisService;

    /**
     * 单线程执行队列：反编译重资源（3GB 级），串行执行避免内存互挤；
     * daemon 线程不阻止 JVM 退出，关闭时由 {@link #shutdown()} 兜底销毁进程。
     */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "reverse-pipeline-runner");
        t.setDaemon(true);
        return t;
    });

    /** 阶段超时看门狗：周期检查当前阶段耗时，超时销毁进程树 */
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "reverse-pipeline-watchdog");
        t.setDaemon(true);
        return t;
    });

    /** 运行中的流水线进程（jobId → process），取消/关闭时销毁进程树 */
    private final ConcurrentHashMap<Long, Process> runningProcesses = new ConcurrentHashMap<>();

    /** 被看门狗按阶段超时终止的作业（失败文案区分"超时"与"脚本报错"） */
    private final ConcurrentHashMap<Long, Boolean> timedOut = new ConcurrentHashMap<>();

    public ReversePipelineRunner(ReverseJobMapper jobMapper,
                                 ReverseUnitMapper unitMapper,
                                 ReverseClassMapper classMapper,
                                 ReverseClassEdgeMapper edgeMapper,
                                 ReverseReceiptMapper receiptMapper,
                                 ReverseArtifactMapper artifactMapper,
                                 ReverseModuleMapper moduleMapper,
                                 ReverseProperties properties,
                                 ReverseAnalysisService analysisService) {
        this.jobMapper = jobMapper;
        this.unitMapper = unitMapper;
        this.classMapper = classMapper;
        this.edgeMapper = edgeMapper;
        this.receiptMapper = receiptMapper;
        this.artifactMapper = artifactMapper;
        this.moduleMapper = moduleMapper;
        this.properties = properties;
        this.analysisService = analysisService;
    }

    /**
     * 提交作业异步执行（create/rerun 成功后调用）。
     * {@code agenthub.reverse.auto-run=false} 时仅排队不执行（兼容旧"仅入库"行为）。
     */
    public void submit(Long jobId) {
        if (!properties.isAutoRun()) {
            log.info("[reverse] auto-run 已关闭，作业保持排队: jobId={}", jobId);
            return;
        }
        try {
            executor.submit(() -> run(jobId));
        } catch (RejectedExecutionException e) {
            log.error("[reverse] 执行队列已关闭，作业保持 QUEUED: jobId={}", jobId);
        }
    }

    /**
     * 取消作业时销毁流水线进程树（python 及其 CFR/jadx 子进程）；
     * 作业不在运行中时为空操作（QUEUED 排队中的作业由 run() 入口的状态检查跳过）。
     */
    public void destroyProcess(Long jobId) {
        Process p = runningProcesses.get(jobId);
        if (p != null) {
            log.info("[reverse] 取消作业，销毁流水线进程树: jobId={}", jobId);
            destroyTree(p);
        }
    }

    /**
     * 重启恢复：启动时把遗留 RUNNING 作业置 FAILED。
     * 为什么不能续跑：流水线是本地子进程，宿主（服务）重启时进程随之消失，
     * 中间产物虽在 workDir 但无进程可接管，统一置 FAILED 由用户重跑
     * （重跑会复用 workDir 的 .done 反编译缓存，代价可控）。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        int n = jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                .eq("status", ReverseStatus.RUNNING.name())
                .set("status", ReverseStatus.FAILED.name())
                .set("error_msg", "服务重启导致作业中断（本地进程随宿主消失，无法续跑），请重跑")
                .set("finished_at", LocalDateTime.now()));
        if (n > 0) {
            log.warn("[reverse] 启动恢复：{} 个遗留 RUNNING 作业已置为 FAILED", n);
        }
    }

    /** 关闭时停队列并销毁仍在运行的流水线进程树 */
    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
        watchdog.shutdownNow();
        runningProcesses.values().forEach(ReversePipelineRunner::destroyTree);
        runningProcesses.clear();
    }

    // ==================== 执行主流程 ====================

    /** 单作业执行：状态机推进 + 子进程 + 入库 + LLM 分析 + DONE/FAILED */
    private void run(Long jobId) {
        ReverseJob job = jobMapper.selectById(jobId);
        if (job == null) {
            log.warn("[reverse] 作业不存在，跳过执行: jobId={}", jobId);
            return;
        }
        // 排队期间可能已被取消/重跑竞争，非 QUEUED 一律跳过
        if (!ReverseStatus.QUEUED.name().equals(job.getStatus())) {
            log.info("[reverse] 作业状态已非 QUEUED（当前 {}），跳过执行: jobId={}", job.getStatus(), jobId);
            return;
        }
        String workDir = job.getWorkDir() == null || job.getWorkDir().isBlank()
                ? Paths.get(properties.getWorkRoot(), job.getJobNo()).toString()
                : job.getWorkDir();
        try {
            // 重跑幂等：清掉上次运行的全部派生数据
            cleanDerived(jobId);
            jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                    .eq("id", jobId)
                    .set("status", ReverseStatus.RUNNING.name())
                    .set("stage", ReverseStage.EXTRACTING.name())
                    .set("progress", 0)
                    .set("work_dir", workDir)
                    .set("started_at", LocalDateTime.now())
                    .set("error_msg", null));
            Files.createDirectories(Paths.get(workDir));
            Path importJson = Paths.get(workDir, "agenthub-import.json");

            // 【新增 2026-12-01】VALIDATING 阶段回执：调 python 前校验源路径存在+可读。
            // 原代码（无此校验，问题：run_pipeline.py 不输出 VALIDATE 阶段行，
            // writeReceipts 永远不写 VALIDATING 回执，详情页「结构化校验」阶段
            // 因无回执一直显示"未开始"，六阶段时间线不完整）：
            //   RunResult result = runPipeline(job, Paths.get(workDir), importJson);
            // 校验失败写 VALIDATING FAIL 回执并抛异常置作业 FAILED（快速失败，
            // 不浪费反编译资源；python 侧 die('EXTRACT') 语义一致）。
            // @author niezhuangzhuang
            validateSources(job, Paths.get(workDir));

            RunResult result = runPipeline(job, Paths.get(workDir), importJson);
            writeReceipts(jobId, result.lines(), result.exitCode() == 0, Paths.get(workDir));
            if (result.exitCode() != 0) {
                throw new IllegalStateException("流水线退出码 " + result.exitCode()
                        + (timedOut.containsKey(jobId) ? "（阶段超时被终止）" : "")
                        + "，详见日志 " + result.logPath());
            }

            importResult(jobId, JSON.readTree(importJson.toFile()));
            registerArtifact(jobId, importJson);
            // 【新增 2026-12-01】结构图单文件 HTML 挂载（RENDER 阶段产物，入库后检测）
            registerGraphHtml(jobId, Paths.get(workDir, "reverse-graph.html"));

            // LLM 模块编排分析（可选开关）：失败只记日志，不阻断作业完成
            if (Boolean.TRUE.equals(job.getLlmAnalyze())) {
                try {
                    analysisService.analyze(jobId);
                } catch (Exception e) {
                    log.warn("[reverse] LLM 模块分析失败（不影响作业完成）: jobId={}", jobId, e);
                }
            }

            jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                    .eq("id", jobId)
                    .set("status", ReverseStatus.DONE.name())
                    .set("progress", 100)
                    .set("finished_at", LocalDateTime.now()));
            log.info("[reverse] 作业完成: jobId={}, jobNo={}", jobId, job.getJobNo());
        } catch (Exception e) {
            // 取消不算失败：cancel 已置 CANCELED
            ReverseJob current = jobMapper.selectById(jobId);
            if (current != null && ReverseStatus.CANCELED.name().equals(current.getStatus())) {
                log.info("[reverse] 作业已取消: jobId={}", jobId);
                return;
            }
            log.error("[reverse] 作业失败: jobId={}", jobId, e);
            jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                    .eq("id", jobId)
                    .set("status", ReverseStatus.FAILED.name())
                    .set("error_msg", truncate(brief(e), 1900))
                    .set("finished_at", LocalDateTime.now()));
        } finally {
            runningProcesses.remove(jobId);
            timedOut.remove(jobId);
        }
    }

    /**
     * 调用 run_pipeline.py：source_packages 非空时逐包执行（每包一个 part JSON，最后合并），
     * 否则整 sourcePath 一次执行。子进程输出重定向流式写入 workDir/pipeline.log
     * （logs 接口读该文件 tail），并按 [STAGE] 行推进作业 stage/progress。
     */
    private RunResult runPipeline(ReverseJob job, Path workDir, Path importJson)
            throws IOException, InterruptedException {
        String python = properties.getPythonExecutable() == null || properties.getPythonExecutable().isBlank()
                ? "python" : properties.getPythonExecutable().trim();
        // 【改造 2026-12-01】脚本路径解析：默认内置 vendor 工具（开箱即用）+ 配置覆盖。
        // 原代码（pipeline-script 必须手配外部绝对路径才能用，问题：工具在项目外，
        // 部署后开箱不可用，空配置直接抛异常）：
        //   String script = properties.getPipelineScript();
        //   if (script == null || script.isBlank()) {
        //       throw new IllegalStateException("未配置 agenthub.reverse.pipeline-script（run_pipeline.py 绝对路径）");
        //   }
        //   Path scriptPath = Paths.get(script);
        //   if (!Files.isRegularFile(scriptPath)) {
        //       throw new IllegalStateException("流水线脚本不存在: " + scriptPath);
        //   }
        // 优先级：pipeline-script 非空 = 自定义工具路径覆盖默认（相对路径基于 user.dir 解析）；
        // 空 = 内置 vendor 工具，按 scriptCandidates 的顺序逐个探测（jar 同级目录 → user.dir
        // → user.dir 父目录 → CWD 相对）；全部不存在才抛异常，错误信息含尝试过的路径。
        // @author niezhuangzhuang
        String configured = properties.getPipelineScript();
        List<String> candidates = scriptCandidates(configured);
        Path scriptPath = candidates.stream().map(Paths::get)
                .filter(Files::isRegularFile).findFirst().orElse(null);
        if (scriptPath == null) {
            throw new IllegalStateException("流水线脚本不存在，已依次尝试: " + String.join("; ", candidates)
                    + "（默认使用内置 vendor/reverse-pipeline，可配置 agenthub.reverse.pipeline-script"
                    + " 指向自定义 run_pipeline.py 覆盖）");
        }
        List<String> sources = resolveSources(job);
        Path logFile = workDir.resolve("pipeline.log");
        List<String> allLines = new ArrayList<>();
        List<Path> partFiles = new ArrayList<>();
        Process last = null;
        try {
            for (int i = 0; i < sources.size(); i++) {
                Path partOut = sources.size() == 1 ? importJson
                        : workDir.resolve("import-part-" + (i + 1) + ".json");
                partFiles.add(partOut);
                // -B：禁止 python 在 vendor/reverse-pipeline 下写 __pycache__（项目目录只放工具，不放副产物）
                List<String> cmd = List.of(python, "-B", scriptPath.toString(),
                        "--src", sources.get(i), "--work", workDir.toString(), "--out", partOut.toString());
                log.info("[reverse] 启动流水线 ({}/{}): jobId={}, cmd={}", i + 1, sources.size(), job.getId(), cmd);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                last = p;
                runningProcesses.put(job.getId(), p);
                timedOut.remove(job.getId());
                AtomicReference<StageSnapshot> stageRef = new AtomicReference<>(
                        new StageSnapshot(ReverseStage.EXTRACTING, System.currentTimeMillis()));
                ScheduledFuture<?> wd = watchdog.scheduleAtFixedRate(
                        () -> checkStageTimeout(job.getId(), p, stageRef), 30, 30, TimeUnit.SECONDS);
                try {
                    // 读输出：tee 到 pipeline.log + 阶段推进（阻塞至进程输出结束）
                    readOutput(p, logFile, allLines, stageRef, job.getId());
                    int code = p.waitFor();
                    if (code != 0) {
                        return new RunResult(code, allLines, logFile);
                    }
                } finally {
                    wd.cancel(false);
                    runningProcesses.remove(job.getId());
                }
            }
            if (partFiles.size() > 1) {
                mergeParts(partFiles, importJson);
                // 【新增 2026-12-01】分批合并后对完整数据重新渲染结构图。
                // 原代码（合并后直接返回，问题：分批时每包各自 RENDER 一次并覆盖同一
                // reverse-graph.html，最终 HTML 只反映最后一包数据，合并结果从未出图）：
                //   if (partFiles.size() > 1) {
                //       mergeParts(partFiles, importJson);
                //   }
                // 调 run_pipeline.py --render-json 只渲染合并 JSON（失败仅记日志不阻断，
                // 与主流程 RENDER 容错一致）；输出行并入 allLines，使 RENDERING 回执
                // summary 取合并渲染的 [RENDER] 行（反映最终产物而非最后一包）。
                // @author niezhuangzhuang
                allLines.addAll(renderMergedGraph(job.getId(), python, scriptPath, workDir, importJson));
            }
            return new RunResult(0, allLines, logFile);
        } finally {
            if (last != null && last.isAlive()) {
                destroyTree(last);
            }
        }
    }

    /**
     * 候选流水线脚本路径（package-private 便于单测）。
     * <p>configured 非空 → 只认该路径（绝对路径直接用，相对路径按 user.dir 解析），保持“配置覆盖内置”语义；
     * 空 → 内置 {@code vendor/reverse-pipeline/run_pipeline.py} 的若干可能位置，按可靠性排序：</p>
     * <ol>
     *   <li>当前代码来源目录（jar 部署时为 jar 所在目录；IDE 运行时为 classes 目录）——
     *       java -jar 无论从哪个 CWD 启动（Windows 服务/NSSM 的 CWD 常是 System32）都能定位；</li>
     *   <li>{@code user.dir}（容器 WORKDIR=/app、bat 里先 cd 的场景）；</li>
     *   <li>{@code user.dir} 父目录（spring-boot:run 的 fork JVM 工作目录是模块 basedir）；</li>
     *   <li>CWD 相对路径。</li>
     * </ol>
     */
    static List<String> scriptCandidates(String configured) {
        List<String> candidates = new ArrayList<>();
        if (configured != null && !configured.isBlank()) {
            Path p = Paths.get(configured.trim());
            candidates.add((p.isAbsolute() ? p
                    : Paths.get(System.getProperty("user.dir")).resolve(p)).normalize().toString());
            return candidates;
        }
        Path vendor = Paths.get("vendor", "reverse-pipeline", "run_pipeline.py");
        Path codeSource = codeSourceDir();
        if (codeSource != null) {
            candidates.add(codeSource.resolve(vendor).normalize().toString());
        }
        Path userDir = Paths.get(System.getProperty("user.dir"));
        candidates.add(userDir.resolve(vendor).normalize().toString());
        Path parentDir = userDir.getParent();
        if (parentDir != null) {
            candidates.add(parentDir.resolve(vendor).normalize().toString());
        }
        candidates.add(vendor.toString());
        return candidates;
    }

    /** 当前代码来源目录：jar → jar 所在目录，classes → classes 目录；取不到返回 null */
    private static Path codeSourceDir() {
        try {
            CodeSource cs = ReversePipelineRunner.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            return dirOfCodeSource(cs.getLocation().toString());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 把 code source 定位串转成本机默认文件系统的目录（package-private 便于单测）。
     * <p>【2026-12-10 修复】Spring Boot 可执行 jar 运行时 location 为
     * {@code jar:file:/…/app.jar!/BOOT-INF/classes!/}：直接 {@code Paths.get(uri)} 得到的是
     * zipfs 的 Path，与默认 FS 的 Path 做 {@code resolve} 会抛
     * {@code ProviderMismatchException}（实测：作业在 EXTRACTING 阶段整体 FAILED）。
     * 这里截出外层 jar 的 file: URI，始终返回默认 FS 的 Path。</p>
     */
    static Path dirOfCodeSource(String location) {
        if (location == null || location.isBlank()) {
            return null;
        }
        int jarIdx = location.indexOf(".jar");
        String fileUrl = jarIdx > 0 ? location.substring(0, jarIdx + 4) : location;
        if (fileUrl.startsWith("jar:")) {
            fileUrl = fileUrl.substring(4);
        }
        java.net.URI uri = java.net.URI.create(fileUrl);
        if (!"file".equalsIgnoreCase(uri.getScheme())) {
            return null;
        }
        Path p = Paths.get(uri).toAbsolutePath();
        return Files.isDirectory(p) ? p : p.getParent();
    }

    /** 作业的输入列表：source_packages JSON 非空 → 逐包；否则整 sourcePath 一次 */
    private List<String> resolveSources(ReverseJob job) {
        if (job.getSourcePackages() != null && !job.getSourcePackages().isBlank()) {
            try {
                List<String> pkgs = JSON.readValue(job.getSourcePackages(), JSON.getTypeFactory()
                        .constructCollectionType(List.class, String.class));
                if (!pkgs.isEmpty()) {
                    return pkgs;
                }
            } catch (Exception e) {
                log.warn("[reverse] source_packages 解析失败，回退整目录执行: jobId={}", job.getId(), e);
            }
        }
        return List.of(job.getSourcePath());
    }

    /**
     * 【新增 2026-12-01】VALIDATING 阶段：调 python 前校验源路径存在+可读并写回执。
     * 原代码（无此校验与回执，问题：run_pipeline.py 不输出 VALIDATE 阶段行，
     * writeReceipts 永远不写 VALIDATING 回执，详情页「结构化校验」阶段一直显示
     * "未开始"，六阶段时间线不完整）：
     *   （run() 中直接 runPipeline，无校验步骤）
     * 校验项：每个 source（source_packages 逐包或整 sourcePath）存在、可读；
     * detail 记录各校验项结果。失败写 VALIDATING FAIL 回执并抛异常置作业 FAILED
     * （快速失败，不浪费反编译资源；与 python 侧 die('EXTRACT', '输入不存在') 语义一致）。
     * 注意：只写回执不推进 job.stage——stage 由 [EXTRACT] 等阶段行单调推进，
     * 若此处把 stage 推到 VALIDATING(ordinal 4)，后续 [EXTRACT](ordinal 0) 行
     * 会被 trackStage 的只进不退逻辑忽略，破坏进度显示。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private void validateSources(ReverseJob job, Path workDir) {
        long t0 = System.currentTimeMillis();
        List<String> sources = resolveSources(job);
        List<String> items = new ArrayList<>();
        boolean ok = true;
        for (String s : sources) {
            Path p = Paths.get(s);
            boolean exists = Files.exists(p);
            boolean readable = exists && Files.isReadable(p)
                    && (Files.isDirectory(p) || Files.isRegularFile(p));
            items.add(truncate(s, 200) + " -> " + (exists ? (readable ? "存在可读" : "不可读") : "不存在"));
            ok &= readable;
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("summary", truncate("源路径校验 " + items.size() + " 项：" + String.join("; ", items), 900));
        detail.put("sources", items);
        detail.put("checked", items.size());
        BigDecimal seconds = BigDecimal.valueOf((System.currentTimeMillis() - t0) / 1000.0);
        if (ok) {
            insertReceipt(job.getId(), ReverseStage.VALIDATING, "PASS", 0, seconds, detail, LocalDateTime.now());
            log.info("[reverse] VALIDATING 源路径校验通过: jobId={}, sources={}", job.getId(), sources.size());
        } else {
            insertReceipt(job.getId(), ReverseStage.VALIDATING, "FAIL", items.size(), seconds, detail, LocalDateTime.now());
            throw new IllegalStateException("源路径校验失败: " + String.join("; ", items));
        }
    }

    /** 读子进程输出：逐行 tee 到 pipeline.log 并按 [STAGE] 行推进 stage/progress */
    private void readOutput(Process p, Path logFile, List<String> allLines,
                            AtomicReference<StageSnapshot> stageRef, Long jobId) throws IOException {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter writer = new PrintWriter(new BufferedWriter(new OutputStreamWriter(
                     Files.newOutputStream(logFile, StandardOpenOption.CREATE, StandardOpenOption.APPEND),
                     StandardCharsets.UTF_8)))) {
            String line;
            while ((line = reader.readLine()) != null) {
                allLines.add(line);
                writer.println(line);
                writer.flush();
                trackStage(line, stageRef, jobId);
            }
        }
    }

    /** 按 [STAGE] 行推进作业 stage/progress（只随阶段序号前进，忽略重复/回退行） */
    private void trackStage(String line, AtomicReference<StageSnapshot> stageRef, Long jobId) {
        Matcher m = STAGE_LINE.matcher(line);
        if (!m.find()) {
            return;
        }
        ReverseStage stage = PY_STAGES.get(m.group(1));
        if (stage == null) {
            return;
        }
        StageSnapshot cur = stageRef.get();
        if (cur != null && cur.stage().ordinal() >= stage.ordinal()) {
            return;
        }
        stageRef.set(new StageSnapshot(stage, System.currentTimeMillis()));
        jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                .eq("id", jobId)
                .set("stage", stage.name())
                .set("progress", stage.getBaseProgress()));
    }

    /** 看门狗：当前阶段耗时超过 stage-timeout-minutes → 销毁进程树（run 感知后置 FAILED） */
    private void checkStageTimeout(Long jobId, Process p, AtomicReference<StageSnapshot> stageRef) {
        StageSnapshot s = stageRef.get();
        if (s == null || !p.isAlive()) {
            return;
        }
        int minutes = properties.getStageTimeoutMinutes();
        if (minutes > 0 && System.currentTimeMillis() - s.startMs() > minutes * 60_000L) {
            timedOut.put(jobId, Boolean.TRUE);
            log.error("[reverse] 阶段 {} 超过 {} 分钟，终止流水线进程: jobId={}", s.stage(), minutes, jobId);
            destroyTree(p);
        }
    }

    // ==================== 回执 ====================

    /**
     * 按流水线日志写阶段回执：每个阶段的最后一条 [STAGE] 汇总行 → PASS 回执
     * （秒数从汇总行的 "(N.Ns)" 解析，DECOMPILE/INDEX 无汇总耗时则为 null）；
     * 汇总行为 "[STAGE] ERROR: ..."（RENDER 容错行，退出码仍 0）→ FAIL 回执
     * 【新增 2026-12-01】原代码把 ERROR 行当汇总行写 PASS，问题：结构图渲染失败时
     * 回执仍显示 PASS，与产物缺失矛盾；失败时已开始但无汇总行的阶段写 FAIL 回执。
     * RENDERING PASS 回执 detail 额外记录结构图 HTML 大小与类边数
     * 【新增 2026-12-01，满足六阶段回执 detail 可核查】。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private void writeReceipts(Long jobId, List<String> lines, boolean success, Path workDir) {
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<String, ReverseStage> entry : PY_STAGES.entrySet()) {
            String token = entry.getKey();
            ReverseStage stage = entry.getValue();
            String summary = null;
            boolean started = false;
            for (String line : lines) {
                Matcher m = STAGE_LINE.matcher(line);
                if (!m.find() || !token.equals(m.group(1))) {
                    continue;
                }
                started = true;
                if (!line.contains("] start")) {
                    summary = line;
                }
            }
            if (summary != null) {
                if (summary.contains("ERROR")) {
                    // 【新增 2026-12-01】[STAGE] ERROR 行（RENDER 失败容错不阻断退出码）：
                    // 原代码 summary=ERROR 行照写 PASS。写 FAIL 回执（errors=1），
                    // 作业不阻断（与 run_pipeline.py 的 RENDER 容错语义一致）。
                    // @author niezhuangzhuang
                    insertReceipt(jobId, stage, "FAIL", 1, parseSeconds(summary),
                            Map.of("summary", truncate(summary, 900)), now);
                    continue;
                }
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("summary", truncate(summary, 900));
                if (stage == ReverseStage.RENDERING) {
                    // 【新增 2026-12-01】RENDERING PASS detail 补结构图 HTML 大小/类边数
                    // @author niezhuangzhuang
                    Path html = workDir.resolve("reverse-graph.html");
                    if (Files.isRegularFile(html)) {
                        try {
                            detail.put("htmlBytes", Files.size(html));
                        } catch (IOException e) {
                            log.warn("[reverse] 读结构图 HTML 大小失败: jobId={}", jobId, e);
                        }
                    }
                    Matcher cm = CLASS_EDGES.matcher(summary);
                    if (cm.find()) {
                        detail.put("classEdges", Long.parseLong(cm.group(1)));
                    }
                }
                insertReceipt(jobId, stage, "PASS", 0, parseSeconds(summary), detail, now);
            } else if (!success && started) {
                insertReceipt(jobId, stage, "FAIL", 1, null,
                        Map.of("summary", "阶段未完成（进程终止）"), now);
            }
        }
    }

    private void insertReceipt(Long jobId, ReverseStage stage, String status, int errors,
                               BigDecimal seconds, Map<String, Object> detail, LocalDateTime now) {
        try {
            receiptMapper.insert(ReverseReceipt.builder()
                    .jobId(jobId)
                    .stage(stage.name())
                    .status(status)
                    .checks(0)
                    .errors(errors)
                    .warnings(0)
                    .seconds(seconds)
                    .detailJson(toJson(detail))
                    .createdAt(now)
                    .build());
        } catch (Exception e) {
            log.warn("[reverse] 写阶段回执失败: jobId={}, stage={}", jobId, stage, e);
        }
    }

    /** 从汇总行解析 "(N.Ns)" 耗时；无则 null */
    private static BigDecimal parseSeconds(String line) {
        Matcher m = SECONDS.matcher(line);
        return m.find() ? BigDecimal.valueOf(Double.parseDouble(m.group(1))) : null;
    }

    // ==================== 入库 ====================

    /** 读 agenthub-import.json 批量入库 unit/class/edge，并回写作业统计 */
    private void importResult(Long jobId, JsonNode doc) {
        List<ReverseUnit> units = new ArrayList<>();
        for (JsonNode u : doc.path("units")) {
            units.add(ReverseUnit.builder()
                    .jobId(jobId)
                    .unitName(textOrNull(u, "name"))
                    .sha256(textOrNull(u, "sha256"))
                    .javaFiles(u.path("fileCount").asInt(0))
                    .seconds(u.hasNonNull("seconds")
                            ? BigDecimal.valueOf(u.path("seconds").asDouble()) : null)
                    .status(textOrNull(u, "status"))
                    .build());
        }
        List<ReverseClassInfo> classes = new ArrayList<>();
        for (JsonNode c : doc.path("classes")) {
            // 【修复 2026-12-01】补源码证据三字段（filePath/startLine/endLine）。
            // 原代码：只入库 fqn/name/pkg/module/methodCount/business，问题：详情页
            //       类检索「证据」列读 filePath/startLine/endLine 恒为空（作业 31 实测
            //       全 null），源码信息缺失；python stage_emit 已补输出这三字段。
            // @author niezhuangzhuang
            classes.add(ReverseClassInfo.builder()
                    .jobId(jobId)
                    .fqn(textOrNull(c, "fqn"))
                    .name(textOrNull(c, "name"))
                    .pkg(textOrNull(c, "pkg"))
                    .module(textOrNull(c, "module"))
                    .filePath(textOrNull(c, "filePath"))
                    .startLine(c.hasNonNull("startLine") ? c.path("startLine").asInt() : null)
                    .endLine(c.hasNonNull("endLine") ? c.path("endLine").asInt() : null)
                    .methodCount(c.path("methodCount").asInt(0))
                    .business(c.path("business").asBoolean(false) ? 1 : 0)
                    .build());
        }
        List<ReverseClassEdge> edges = new ArrayList<>();
        for (JsonNode e : doc.path("edges")) {
            edges.add(ReverseClassEdge.builder()
                    .jobId(jobId)
                    .fromFqn(textOrNull(e, "from"))
                    .toFqn(textOrNull(e, "to"))
                    .weight(e.path("weight").asInt(1))
                    .build());
        }
        if (!units.isEmpty()) {
            Db.saveBatch(units);
        }
        if (!classes.isEmpty()) {
            Db.saveBatch(classes);
        }
        if (!edges.isEmpty()) {
            Db.saveBatch(edges);
        }
        int methods = classes.stream()
                .mapToInt(c -> c.getMethodCount() == null ? 0 : c.getMethodCount()).sum();
        jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                .eq("id", jobId)
                .set("unit_count", units.size())
                .set("class_count", classes.size())
                .set("method_count", methods)
                .set("edge_count", edges.size()));
        log.info("[reverse] 入库完成: jobId={}, units={}, classes={}, edges={}",
                jobId, units.size(), classes.size(), edges.size());
    }

    /** 登记导入 JSON 为 JSON_INDEX 产物（LOCAL + sha256 + bytes） */
    private void registerArtifact(Long jobId, Path importJson) throws IOException {
        byte[] content = Files.readAllBytes(importJson);
        artifactMapper.insert(ReverseArtifact.builder()
                .jobId(jobId)
                .kind(ArtifactKind.JSON_INDEX.name())
                .path(importJson.toString())
                .storage("LOCAL")
                .sha256(sha256(content))
                .bytes((long) content.length)
                .build());
    }

    /**
     * 【新增 2026-12-01】登记结构图单文件 HTML 为 HTML_STANDALONE 产物
     * （复用 {@link #registerArtifact} 的 JSON_INDEX 挂载模式：LOCAL + sha256 + bytes，
     * path 指向 work 目录实际文件）。前端结构图页按 kind=HTML_STANDALONE 走
     * preview-token iframe 直接预览（ArtifactKind.isPreviewable=true）。
     * <p>向后兼容：RENDER 失败或旧版流水线无此文件时跳过挂载不报错
     * （HTML 为附加产物，不影响作业完成与数据入库）。</p>
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private void registerGraphHtml(Long jobId, Path html) {
        if (!Files.isRegularFile(html)) {
            log.info("[reverse] 结构图 HTML 不存在，跳过挂载: jobId={}, path={}", jobId, html);
            return;
        }
        try {
            byte[] content = Files.readAllBytes(html);
            artifactMapper.insert(ReverseArtifact.builder()
                    .jobId(jobId)
                    .kind(ArtifactKind.HTML_STANDALONE.name())
                    .path(html.toString())
                    .storage("LOCAL")
                    .sha256(sha256(content))
                    .bytes((long) content.length)
                    .build());
            log.info("[reverse] 结构图产物已挂载: jobId={}, kind=HTML_STANDALONE, bytes={}",
                    jobId, content.length);
        } catch (Exception e) {
            log.warn("[reverse] 结构图产物挂载失败（不影响作业完成）: jobId={}", jobId, e);
        }
    }

    /**
     * 【新增 2026-12-01】分批合并后对完整数据重新渲染结构图：
     * 调 run_pipeline.py --render-json（只渲染模式，跳过解包/反编译/索引/EMIT）。
     * 原代码（合并后直接返回，问题：分批时每包各自 RENDER 一次并覆盖同一
     * reverse-graph.html，最终 HTML 只反映最后一包数据，合并结果从未出图）：
     *   if (partFiles.size() > 1) {
     *       mergeParts(partFiles, importJson);
     *   }
     * 失败仅记日志不阻断（与主流程 RENDER 容错一致，HTML 为附加产物）。
     * 返回渲染输出行（含合并渲染的 [RENDER] 汇总行，供 RENDERING 回执取用）；
     * 失败/异常返回空列表。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private List<String> renderMergedGraph(Long jobId, String python, Path scriptPath,
                                           Path workDir, Path importJson) {
        try {
            // -B：同主流程，禁止写 __pycache__ 到 vendor 目录
            List<String> cmd = List.of(python, "-B", scriptPath.toString(),
                    "--render-json", importJson.toString(), "--work", workDir.toString());
            log.info("[reverse] 合并后重新渲染结构图: jobId={}, cmd={}", jobId, cmd);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            List<String> lines = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            }
            int code = p.waitFor();
            if (code != 0) {
                log.warn("[reverse] 合并后渲染结构图退出码 {}（不阻断）: jobId={}, output={}",
                        code, jobId, String.join("\n", lines));
                return List.of();
            }
            log.info("[reverse] 合并后结构图渲染完成: jobId={}, output={}", jobId, String.join("\n", lines));
            return lines;
        } catch (Exception e) {
            log.warn("[reverse] 合并后渲染结构图失败（不影响作业完成）: jobId={}", jobId, e);
            return List.of();
        }
    }

    /** 重跑幂等：清掉该作业上次的全部派生数据（回执/产物/单元/类/边/模块分析） */
    private void cleanDerived(Long jobId) {
        receiptMapper.delete(new QueryWrapper<ReverseReceipt>().eq("job_id", jobId));
        artifactMapper.delete(new QueryWrapper<ReverseArtifact>().eq("job_id", jobId));
        unitMapper.delete(new QueryWrapper<ReverseUnit>().eq("job_id", jobId));
        classMapper.delete(new QueryWrapper<ReverseClassInfo>().eq("job_id", jobId));
        edgeMapper.delete(new QueryWrapper<ReverseClassEdge>().eq("job_id", jobId));
        moduleMapper.delete(new QueryWrapper<ReverseModule>().eq("job_id", jobId));
    }

    /**
     * 多包结果合并为单一 agenthub-import.json：units 顺序拼接；
     * classes 按 fqn 去重（先到先得，跨包共享 jar 的类只留一份）；
     * edges 按 from+to 去重并累加 weight；job 取第一包的元数据、统计重算。
     */
    private void mergeParts(List<Path> partFiles, Path importJson) throws IOException {
        JsonNode first = JSON.readTree(partFiles.get(0).toFile());
        List<JsonNode> units = new ArrayList<>();
        Map<String, JsonNode> classes = new LinkedHashMap<>();
        Map<String, int[]> edges = new LinkedHashMap<>();
        List<JsonNode> edgeNodes = new ArrayList<>();
        for (Path part : partFiles) {
            JsonNode doc = JSON.readTree(part.toFile());
            doc.path("units").forEach(units::add);
            for (JsonNode c : doc.path("classes")) {
                classes.putIfAbsent(c.path("fqn").asText(""), c);
            }
            for (JsonNode e : doc.path("edges")) {
                String key = e.path("from").asText("") + "\u0000" + e.path("to").asText("");
                int[] idx = edges.get(key);
                if (idx == null) {
                    edges.put(key, new int[]{edgeNodes.size()});
                    edgeNodes.add(e);
                } else {
                    JsonNode kept = edgeNodes.get(idx[0]);
                    ((ObjectNode) kept).put(
                            "weight", kept.path("weight").asInt(1) + e.path("weight").asInt(1));
                }
            }
        }
        ObjectNode merged = JSON.createObjectNode();
        ObjectNode job = merged.putObject("job");
        job.set("name", first.path("job").path("name"));
        job.set("sourceType", first.path("job").path("sourceType"));
        job.set("sourcePath", first.path("job").path("sourcePath"));
        ObjectNode stats = job.putObject("stats");
        stats.set("apps", first.path("job").path("stats").path("apps"));
        stats.put("unitsTotal", units.size());
        stats.put("classes", classes.size());
        stats.put("methods", classes.values().stream()
                .mapToInt(c -> c.path("methodCount").asInt(0)).sum());
        stats.put("edges", edgeNodes.size());
        merged.set("units", JSON.valueToTree(units));
        merged.set("classes", JSON.valueToTree(classes.values()));
        merged.set("edges", JSON.valueToTree(edgeNodes));
        JSON.writeValue(importJson.toFile(), merged);
        log.info("[reverse] 多包结果已合并: parts={}, classes={}, edges={}",
                partFiles.size(), classes.size(), edgeNodes.size());
    }

    // ==================== 辅助 ====================

    private static String textOrNull(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.path(field).asText() : null;
    }

    private static String toJson(Object o) {
        try {
            return JSON.writeValueAsString(o);
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    private static String sha256(byte[] content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 计算失败", e);
        }
    }

    private static void destroyTree(Process p) {
        try {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
        } finally {
            p.destroyForcibly();
        }
    }

    private static String brief(Exception e) {
        String msg = e.getMessage();
        return msg == null || msg.isBlank() ? e.getClass().getSimpleName() : msg;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** 阶段快照：当前阶段 + 进入时刻（看门狗判超时用） */
    private record StageSnapshot(ReverseStage stage, long startMs) {
    }

    /** 一次流水线执行结果：退出码 + 全部输出行 + 日志路径 */
    private record RunResult(int exitCode, List<String> lines, Path logPath) {
    }
}
