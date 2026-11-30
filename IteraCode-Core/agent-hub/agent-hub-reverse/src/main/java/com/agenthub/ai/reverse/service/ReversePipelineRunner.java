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
 * [EXTRACT]/[DECOMPILE]/[INDEX]/[EMIT] 阶段行推进 {@link ReverseStage}
 * （EXTRACTING/DECOMPILING/INDEXING/GRAPHING，每阶段完成写一条 receipt）→
 * 读 agenthub-import.json 批量入库 unit/class/edge → DONE（progress=100）。
 * VALIDATING/RENDERING 两阶段 run_pipeline.py 不涉及，不写对应回执。</p>
 *
     * <p>取消：{@link #destroyProcess(Long)} 销毁进程树（python 及其 CFR/jadx 子进程）；
 * 超时：看门狗按 {@code agenthub.reverse.stage-timeout-minutes} 检查当前阶段耗时，
 * 超时销毁进程并置 FAILED；重启恢复：本地进程随宿主消失无法续跑，
 * 启动时把遗留 RUNNING 作业统一置 FAILED（见 {@link #recoverOnStartup()}）。</p>
 *
 * <p>重跑幂等：执行前清掉该作业上次的 receipt/artifact/unit/class/edge/module 派生数据。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-30
 */
@Slf4j
@Component
public class ReversePipelineRunner {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** run_pipeline.py 进度行前缀：[STAGE] xxx */
    private static final Pattern STAGE_LINE = Pattern.compile("^\\[(\\w+)\\]");

    /** 阶段汇总行里的耗时：(12.3s) */
    private static final Pattern SECONDS = Pattern.compile("\\((\\d+(?:\\.\\d+)?)s\\)");

    /**
     * python 阶段 → ReverseStage 映射（保持执行顺序）。
     * run_pipeline.py 的 EMIT 产出类/边数据（即依赖图数据），映射到 GRAPHING；
     * VALIDATING/RENDERING 该脚本不涉及。
     */
    private static final Map<String, ReverseStage> PY_STAGES = new LinkedHashMap<>();

    static {
        PY_STAGES.put("EXTRACT", ReverseStage.EXTRACTING);
        PY_STAGES.put("DECOMPILE", ReverseStage.DECOMPILING);
        PY_STAGES.put("INDEX", ReverseStage.INDEXING);
        PY_STAGES.put("EMIT", ReverseStage.GRAPHING);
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

            RunResult result = runPipeline(job, Paths.get(workDir), importJson);
            writeReceipts(jobId, result.lines(), result.exitCode() == 0);
            if (result.exitCode() != 0) {
                throw new IllegalStateException("流水线退出码 " + result.exitCode()
                        + (timedOut.containsKey(jobId) ? "（阶段超时被终止）" : "")
                        + "，详见日志 " + result.logPath());
            }

            importResult(jobId, JSON.readTree(importJson.toFile()));
            registerArtifact(jobId, importJson);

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
        String script = properties.getPipelineScript();
        if (script == null || script.isBlank()) {
            throw new IllegalStateException("未配置 agenthub.reverse.pipeline-script（run_pipeline.py 绝对路径）");
        }
        Path scriptPath = Paths.get(script);
        if (!Files.isRegularFile(scriptPath)) {
            throw new IllegalStateException("流水线脚本不存在: " + scriptPath);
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
                List<String> cmd = List.of(python, scriptPath.toString(),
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
            }
            return new RunResult(0, allLines, logFile);
        } finally {
            if (last != null && last.isAlive()) {
                destroyTree(last);
            }
        }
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
     * 失败时已开始但无汇总行的阶段写 FAIL 回执。
     */
    private void writeReceipts(Long jobId, List<String> lines, boolean success) {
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
                insertReceipt(jobId, stage, "PASS", 0, parseSeconds(summary), summary, now);
            } else if (!success && started) {
                insertReceipt(jobId, stage, "FAIL", 1, null, "阶段未完成（进程终止）", now);
            }
        }
    }

    private void insertReceipt(Long jobId, ReverseStage stage, String status, int errors,
                               BigDecimal seconds, String summary, LocalDateTime now) {
        try {
            receiptMapper.insert(ReverseReceipt.builder()
                    .jobId(jobId)
                    .stage(stage.name())
                    .status(status)
                    .checks(0)
                    .errors(errors)
                    .warnings(0)
                    .seconds(seconds)
                    .detailJson(toJson(Map.of("summary", truncate(summary, 900))))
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
            classes.add(ReverseClassInfo.builder()
                    .jobId(jobId)
                    .fqn(textOrNull(c, "fqn"))
                    .name(textOrNull(c, "name"))
                    .pkg(textOrNull(c, "pkg"))
                    .module(textOrNull(c, "module"))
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
