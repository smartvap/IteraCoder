package com.agenthub.ai.reverse.service;
import com.agenthub.ai.reverse.config.ReverseProperties;

import com.agenthub.ai.reverse.constant.ArtifactKind;
import com.agenthub.ai.reverse.constant.ReverseStatus;
// 【新增 2026-12-01】源码查看/下载的路径越界/文件缺失等业务拒绝须携带明确错误码返回
import com.agenthub.ai.reverse.common.SourceAccessException;
import com.agenthub.ai.reverse.dto.JobCreateRequest;
import com.agenthub.ai.reverse.dto.JobLogResponse;
import com.agenthub.ai.reverse.dto.SourceBrowseResult;
// 【新增 2026-12-01】源码查看响应体（行内容+行号区间+截断标记）
import com.agenthub.ai.reverse.dto.SourceViewResult;
// 【新增 2026-12-01】源码目录树节点（详情页「项目模块」数据源）
import com.agenthub.ai.reverse.dto.SourceTreeNode;
import com.agenthub.ai.reverse.entity.ReverseArtifact;
// 【新增 2026-12-01】删除作业需要按 job_id 删除类依赖边/LLM 模块分析/反编译单元三张关联表（其余四张原有）
import com.agenthub.ai.reverse.entity.ReverseClassEdge;
import com.agenthub.ai.reverse.entity.ReverseClassInfo;
import com.agenthub.ai.reverse.entity.ReverseJob;
import com.agenthub.ai.reverse.entity.ReverseModule;
import com.agenthub.ai.reverse.entity.ReverseReceipt;
import com.agenthub.ai.reverse.entity.ReverseToolCall;
import com.agenthub.ai.reverse.entity.ReverseUnit;
import com.agenthub.ai.reverse.mapper.ReverseArtifactMapper;
// 【新增 2026-12-01】删除作业需要操作类依赖边/LLM 模块分析/反编译单元三个 mapper（其余五个原有）
import com.agenthub.ai.reverse.mapper.ReverseClassEdgeMapper;
import com.agenthub.ai.reverse.mapper.ReverseClassMapper;
import com.agenthub.ai.reverse.mapper.ReverseJobMapper;
import com.agenthub.ai.reverse.mapper.ReverseModuleMapper;
import com.agenthub.ai.reverse.mapper.ReverseReceiptMapper;
import com.agenthub.ai.reverse.mapper.ReverseToolCallMapper;
import com.agenthub.ai.reverse.mapper.ReverseUnitMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
// 【新增 2026-12-01】删除作业在事务内删除全部关联表数据；磁盘目录清理注册 afterCommit（事务提交成功后才删）
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 逆向作业业务服务：作业分页/详情/创建/取消/重跑、回执/产物/日志/类索引/工具调用查询、
 * 产物下载文件解析与预览 token 管理。
 *
 * <p>复用 B-01/B-02 既有数据访问：entity（ReverseJob/ReverseReceipt/ReverseArtifact/
 * ReverseClassInfo/ReverseToolCall）与对应 mapper 直接注入使用，不新建表与 SQL。</p>
 *
 * <p>状态迁移集中在本服务发生（见 {@link ReverseStatus}）；【改造 2026-11-30】流水线 Runner
 * （B-04）已接入：create/rerun 成功后提交 {@link ReversePipelineRunner} 异步执行。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
@Slf4j
@Service
public class ReverseJobService {

    /** 作业号时间部分格式：RV + yyyyMMddHHmmss + 3 位序号 */
    private static final DateTimeFormatter JOB_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 预览 token 有效期：5 分钟 */
    private static final long PREVIEW_TOKEN_TTL_MS = 5 * 60 * 1000L;

    /** 类检索默认条数 */
    private static final int CLASS_SEARCH_DEFAULT_LIMIT = 50;
    /** 类检索条数上限（防止大结果集） */
    private static final int CLASS_SEARCH_MAX_LIMIT = 500;

    /** 【新增 2026-11-24】包文件后缀（浏览目录时识别部署包；小写比较） */
    private static final String[] PACKAGE_EXTENSIONS = {".tar.gz", ".tgz", ".jar", ".war", ".zip"};

    /** 【新增 2026-12-01】源码查看单次返回行数上限（超出截断并标记 truncated） */
    private static final int SOURCE_VIEW_MAX_LINES = 5000;

    /** 【新增 2026-12-01】源码查看单次返回字节上限（约 1MB，粗粒度保护超长行） */
    private static final long SOURCE_VIEW_MAX_BYTES = 1024L * 1024L;

    /** 【新增 2026-12-01】允许在线查看的文本源码后缀白名单（小写比较；反编译输出为 .java，另放开常见文本配置） */
    private static final String[] SOURCE_VIEW_EXTENSIONS = {".java", ".xml", ".properties", ".txt", ".md", ".yml", ".yaml", ".sql"};

    /** 【新增 2026-11-24】packages 列表 JSON 序列化（线程安全，仅 writeValueAsString 无日期等复杂类型） */
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ReverseJobMapper jobMapper;
    private final ReverseReceiptMapper receiptMapper;
    private final ReverseArtifactMapper artifactMapper;
    private final ReverseClassMapper classMapper;
    private final ReverseToolCallMapper toolCallMapper;
    // 【新增 2026-12-01】删除作业需要按 job_id 清空反编译单元/类依赖边/LLM 模块分析三张关联表；
    // 原代码：无这三个字段（此前无删除功能，仅 Runner 内部 cleanDerived 用到其中三个 mapper）
    private final ReverseUnitMapper unitMapper;
    private final ReverseClassEdgeMapper edgeMapper;
    private final ReverseModuleMapper moduleMapper;
    private final ReverseProperties properties;
    /** 【新增 2026-11-30】流水线 Runner（B-04）：create/rerun 成功后提交异步执行 */
    private final ReversePipelineRunner runner;

    /** 预览 token → 条目（产物 ID + 过期时间戳毫秒）；内存存储，定时清理过期项 */
    private final ConcurrentHashMap<String, PreviewTokenEntry> previewTokens = new ConcurrentHashMap<>();

    public ReverseJobService(ReverseJobMapper jobMapper,
                             ReverseReceiptMapper receiptMapper,
                             ReverseArtifactMapper artifactMapper,
                             ReverseClassMapper classMapper,
                             ReverseToolCallMapper toolCallMapper,
                             // 【新增 2026-12-01】构造器新增三个关联表 mapper 参数（配合删除作业功能注入）
                             ReverseUnitMapper unitMapper,
                             ReverseClassEdgeMapper edgeMapper,
                             ReverseModuleMapper moduleMapper,
                             ReverseProperties properties,
                             ReversePipelineRunner runner) {
        this.jobMapper = jobMapper;
        this.receiptMapper = receiptMapper;
        this.artifactMapper = artifactMapper;
        this.classMapper = classMapper;
        this.toolCallMapper = toolCallMapper;
        this.unitMapper = unitMapper;
        this.edgeMapper = edgeMapper;
        this.moduleMapper = moduleMapper;
        this.properties = properties;
        this.runner = runner;
    }

    /**
     * 分页+筛选查询作业列表：name 模糊（like）、status 精确（eq）、sourcePath 前缀匹配，
     * 按 created_at 降序。
     * 【适配 2026-11-24】新增可选 sourcePath 前缀筛选（问答页按工作目录匹配该目录作业）。
     * 原代码：public Page&lt;ReverseJob&gt; page(String name, String status, long pageNum, long pageSize)，
     *         仅 name/status 筛选。
     * 问题：问答页「选择工作目录」需要按目录匹配该目录下的逆向作业，无此筛选无法实现。
     * @param sourcePath 目录绝对路径，可空；归一化后前缀匹配（likeRight），
     *                   大小写不敏感依赖 MySQL 默认 _ci collation（Windows 路径大小写不敏感语义一致）
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    public Page<ReverseJob> page(String name, String status, String sourcePath, long pageNum, long pageSize) {
        QueryWrapper<ReverseJob> wrapper = new QueryWrapper<>();
        if (name != null && !name.isBlank()) {
            wrapper.like("name", name.trim());
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq("status", status.trim());
        }
        if (sourcePath != null && !sourcePath.isBlank()) {
            // 归一化（绝对路径 + normalize，与入库 insertJob 的存储形态一致）后前缀匹配；
            // 反斜杠/%/_ 在 MySQL LIKE 中是转义符或通配符，Windows 路径必含 \，须先转义
            wrapper.likeRight("source_path", escapeLike(normalizePath(sourcePath)));
        }
        wrapper.orderByDesc("created_at");
        return jobMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
    }

    /**
     * 【新增 2026-11-24】路径归一化：绝对路径 + normalize（统一分隔符、消解 .. 与大小写无关，
     * 与 insertJob 入库存储形态一致，保证前缀可比）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    private static String normalizePath(String path) {
        return Paths.get(path.trim()).toAbsolutePath().normalize().toString();
    }

    /**
     * 【新增 2026-11-24】LIKE 值转义：\ → \\、% → \%、_ → \_（MySQL 默认转义符为反斜杠），
     * 防止路径中的反斜杠/下划线被当作通配符导致匹配范围错误。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * 作业详情（不存在抛 IllegalArgumentException）。
     */
    public ReverseJob getById(Long id) {
        ReverseJob job = jobMapper.selectById(id);
        if (job == null) {
            throw new IllegalArgumentException("作业不存在: " + id);
        }
        return job;
    }

    /**
     * 【改造 2026-11-24】浏览来源目录（供前端"浏览选择"对话框逐级进入挑选部署包）。
     * 功能：path 空 → 用 File.listRoots() 列本地盘符（如 C:\、D:\，映射为可进入的目录条目）；
     * path 非空 → 校验存在且是目录（不存在报友好错误）后，列子目录与包文件
     * （后缀 .tar.gz/.tgz/.jar/.war/.zip，含大小字节数），目录与文件均按名排序。
     * 原代码：
     *   List&lt;Path&gt; roots = allowedRoots();
     *   if (path == null || path.isBlank()) { ...列 allowedSourceRoots 各白名单根目录... }
     *   Path dir = Paths.get(path.trim()).toAbsolutePath().normalize();
     *   requireAllowed(dir);
     *   if (!Files.isDirectory(dir)) { throw new IllegalArgumentException("路径不是目录: " + dir); }
     *   ...
     *   String parent = roots.contains(dir) ? null : (dir.getParent() == null ? null : dir.getParent().toString());
     * 问题：白名单把浏览范围限制在 allowedSourceRoots 内，无法浏览本地任意目录挑选部署包。
     * 决策背景：用户是系统所有者，本地部署内部使用，明确拍板去掉白名单限制（2026-11-24）；
     * 原白名单设计目的是防越权扫描/目录穿越，现按用户授权放开，保留此说明便于回溯。
     * @param path 要浏览的目录绝对路径；空/null 表示列本地盘符根列表
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    public SourceBrowseResult browse(String path) {
        if (path == null || path.isBlank()) {
            // 根列表：File.listRoots() 列本地盘符（Windows 下为 C:\、D:\ 等），name 与 path 均为盘符根
            List<SourceBrowseResult.Entry> rootDirs = new ArrayList<>();
            for (File root : File.listRoots()) {
                rootDirs.add(new SourceBrowseResult.Entry(root.getPath(), root.getPath(), null));
            }
            rootDirs.sort(Comparator.comparing(SourceBrowseResult.Entry::getName,
                    String.CASE_INSENSITIVE_ORDER));
            return new SourceBrowseResult("", null, rootDirs, List.of());
        }
        Path dir = Paths.get(path.trim()).toAbsolutePath().normalize();
        if (!Files.exists(dir)) {
            throw new IllegalArgumentException("路径不存在: " + dir);
        }
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("路径不是目录: " + dir);
        }
        List<SourceBrowseResult.Entry> dirs = new ArrayList<>();
        List<SourceBrowseResult.Entry> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.forEach(p -> {
                String name = String.valueOf(p.getFileName());
                if (Files.isDirectory(p)) {
                    dirs.add(new SourceBrowseResult.Entry(name, p.toString(), null));
                } else if (isPackageFile(name)) {
                    Long size = null;
                    try {
                        size = Files.size(p);
                    } catch (IOException ignored) {
                        // 大小读取失败不阻断浏览，size 保持 null
                    }
                    files.add(new SourceBrowseResult.Entry(name, p.toString(), size));
                }
            });
        } catch (IOException e) {
            throw new IllegalArgumentException("读取目录失败: " + dir + "，原因: " + e.getMessage());
        }
        Comparator<SourceBrowseResult.Entry> byName =
                Comparator.comparing(SourceBrowseResult.Entry::getName, String.CASE_INSENSITIVE_ORDER);
        dirs.sort(byName);
        files.sort(byName);
        // 父目录：盘符根（如 D:\）getParent() 为 null，前端据此隐藏"上一级"
        // 【改造 2026-11-24】原代码 roots.contains(dir) 判断白名单根，白名单已去掉，仅保留盘符根判断
        String parent = dir.getParent() == null ? null : dir.getParent().toString();
        return new SourceBrowseResult(dir.toString(), parent, dirs, files);
    }

    /**
     * 创建作业：校验 authorized=true 且 sourcePath 存在（目录或文件均可），
     * 入库 status=QUEUED、progress=0，作业号 RV+yyyyMMddHHmmss+3 位序号。
     * <p>【改造 2026-11-24】去掉 allowedSourceRoots 白名单校验（决策背景见方法内注释）。</p>
     * <p>【重构 2026-11-24】支持包级选择与超阈值自动分批，返回值由单条改为列表：</p>
     * <ul>
     *   <li>packages 非空：逐个校验在白名单内且文件存在，只逆向选中包；
     *       数量超 batch-size（默认 20）拆成多条作业（name 加"批次 i/N"）。</li>
     *   <li>packages 空：sourcePath 为目录时扫描目录下包文件，总数超 batch-size 拆多条
     *       （每条 packages=该批文件列表 JSON、packageCount=该批数量）；不超则单条
     *       （packages=全部文件或目录为空时 null=整目录）。</li>
     * </ul>
     * <p>原代码：public ReverseJob create(JobCreateRequest req)，单条入库、无 packages/分批概念；
     * 问题：目录下包过多时单作业负载过大，且无法只逆向勾选的包。</p>
     * <p>流水线 Runner（B-04）接入后由状态机调度执行，当前仅入库排队。</p>
     *
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    public List<ReverseJob> create(JobCreateRequest req) {
        if (req == null || req.getSourcePath() == null || req.getSourcePath().isBlank()) {
            throw new IllegalArgumentException("sourcePath 不能为空");
        }
        if (!Boolean.TRUE.equals(req.getAuthorized())) {
            throw new IllegalArgumentException("必须确认 authorized=true 才允许扫描该来源");
        }
        Path source = Paths.get(req.getSourcePath().trim()).toAbsolutePath().normalize();
        // 【改造 2026-11-24】去掉 allowedSourceRoots 白名单校验，改为仅校验路径存在（目录或文件均可）。
        // 原代码：requireAllowed(source); —— sourcePath 必须落在配置白名单内，否则抛
        //   IllegalArgumentException("sourcePath 不在允许的来源根目录内(allowedSourceRoots): " + source)
        // 问题：白名单限制新建作业只能选 allowedSourceRoots 内路径，无法选本地任意目录。
        // 决策背景：用户是系统所有者，本地部署内部使用，明确拍板去掉白名单限制（2026-11-24）；
        // 原白名单设计目的是防越权扫描/目录穿越，现按用户授权放开，保留此说明便于回溯。
        if (!Files.exists(source)) {
            throw new IllegalArgumentException("来源路径不存在: " + source);
        }
        int batchSize = properties.getBatchSize() > 0 ? properties.getBatchSize() : 20;
        String baseName = req.getName() == null || req.getName().isBlank()
                ? String.valueOf(source.getFileName()) : req.getName().trim();
        String sourceType = req.getSourceType() == null || req.getSourceType().isBlank()
                ? inferSourceType(source) : req.getSourceType().trim();

        // 场景一：前端勾选了指定包文件 → 只逆向选中的包
        if (req.getPackages() != null && !req.getPackages().isEmpty()) {
            List<Path> selected = new ArrayList<>();
            for (String pkg : req.getPackages()) {
                if (pkg == null || pkg.isBlank()) {
                    continue;
                }
                Path p = Paths.get(pkg.trim()).toAbsolutePath().normalize();
                // 【改造 2026-11-24】去掉 requireAllowed(p) 白名单校验（决策背景同上，2026-11-24 用户拍板放开），
                // 仅保留文件存在性校验
                if (!Files.isRegularFile(p)) {
                    throw new IllegalArgumentException("选中的包文件不存在: " + p);
                }
                selected.add(p);
            }
            if (selected.isEmpty()) {
                throw new IllegalArgumentException("packages 全为空路径");
            }
            List<List<Path>> batches = partition(selected, batchSize);
            List<ReverseJob> jobs = new ArrayList<>();
            for (int i = 0; i < batches.size(); i++) {
                String name = batches.size() > 1
                        ? baseName + " 批次 " + (i + 1) + "/" + batches.size() : baseName;
                jobs.add(insertJob(sourceType, source, name, batches.get(i),
                        Boolean.TRUE.equals(req.getLlmAnalyze())));
            }
            log.info("[reverse] 作业已创建排队(勾选包): count={}, jobs={}", selected.size(), jobs.size());
            return jobs;
        }

        // 场景二：整目录 → 扫描目录下包文件，超阈值自动分批
        if (Files.isDirectory(source)) {
            List<Path> found = scanPackages(source);
            if (!found.isEmpty()) {
                List<List<Path>> batches = partition(found, batchSize);
                List<ReverseJob> jobs = new ArrayList<>();
                for (int i = 0; i < batches.size(); i++) {
                    String name = batches.size() > 1
                            ? baseName + " 批次 " + (i + 1) + "/" + batches.size() : baseName;
                    jobs.add(insertJob(sourceType, source, name, batches.get(i),
                            Boolean.TRUE.equals(req.getLlmAnalyze())));
                }
                log.info("[reverse] 作业已创建排队(目录分批): packages={}, jobs={}", found.size(), jobs.size());
                return jobs;
            }
            // 目录下没有包文件 → 保持旧行为：单条作业整目录交给流水线处理
        }
        ReverseJob job = insertJob(sourceType, source, baseName, null,
                Boolean.TRUE.equals(req.getLlmAnalyze()));
        log.info("[reverse] 作业已创建排队: id={}, jobNo={}, sourcePath={}",
                job.getId(), job.getJobNo(), job.getSourcePath());
        return List.of(job);
    }

    /**
     * 【新增 2026-11-24】入库一条作业（create 的公共落库路径）。
     * 功能：packages 非空时序列化为 JSON 存 source_packages、packageCount=该批数量；
     * null=整目录逆向（source_packages 落 NULL，兼容既有数据语义）。
     * 【改造 2026-11-30】B-04 Runner 接入：入库成功即提交异步执行
     * （auto-run 关闭时 Runner 内部仅记日志保持排队）。
     * 原代码：内联在 create 方法体中（仅单条、无 sourcePackages/packageCount 赋值）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24，2026-11-30
     */
    private ReverseJob insertJob(String sourceType, Path source, String name, List<Path> packages,
                                 boolean llmAnalyze) {
        ReverseJob job = ReverseJob.builder()
                .jobNo(nextJobNo())
                .name(name)
                .sourceType(sourceType)
                .sourcePath(source.toString())
                .sourcePackages(packages == null ? null : toJson(packages))
                .packageCount(packages == null ? null : packages.size())
                .llmAnalyze(llmAnalyze)
                .status(ReverseStatus.QUEUED.name())
                .progress(0)
                .createdAt(LocalDateTime.now())
                .build();
        jobMapper.insert(job);
        // 【新增 2026-11-30】B-04 Runner：入库成功即提交异步执行
        runner.submit(job.getId());
        return job;
    }

    /**
     * 【删除 2026-11-24】allowedRoots()/requireAllowed() 两个白名单辅助方法已移除（本次变更产生的孤儿代码）。
     * 原代码：
     *   private List&lt;Path&gt; allowedRoots() { ...归一化 properties.getAllowedSourceRoots()... }
     *   private void requireAllowed(Path path) {
     *       boolean allowed = allowedRoots().stream().anyMatch(path::startsWith);
     *       if (!allowed) {
     *           throw new IllegalArgumentException("sourcePath 不在允许的来源根目录内(allowedSourceRoots): " + path);
     *       }
     *   }
     * 问题：browse/create 已去掉白名单校验（决策背景：用户是系统所有者，本地部署内部使用，
     * 明确拍板去掉白名单限制 2026-11-24），两方法无调用点，保留即为死代码。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */

    /**
     * 【新增 2026-11-24】扫描目录下的包文件（.tar.gz/.tgz/.jar/.war/.zip），按文件名排序。
     * 原代码：无此方法（此前不支持目录包扫描与分批）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    private List<Path> scanPackages(Path dir) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> isPackageFile(String.valueOf(p.getFileName())))
                    .sorted(Comparator.comparing(p -> String.valueOf(p.getFileName()),
                            String.CASE_INSENSITIVE_ORDER))
                    .toList();
        } catch (IOException e) {
            throw new IllegalArgumentException("读取目录失败: " + dir + "，原因: " + e.getMessage());
        }
    }

    /** 【新增 2026-11-24】按文件名后缀判断是否部署包（小写比较） */
    private static boolean isPackageFile(String name) {
        String lower = name.toLowerCase();
        for (String ext : PACKAGE_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    /** 【新增 2026-11-24】按 batch 大小切分列表（batches = ceil(n/size) 批） */
    private static <T> List<List<T>> partition(List<T> list, int size) {
        List<List<T>> batches = new ArrayList<>();
        for (int i = 0; i < list.size(); i += size) {
            batches.add(list.subList(i, Math.min(i + size, list.size())));
        }
        return batches;
    }

    /** 【新增 2026-11-24】包路径列表序列化为 JSON 数组字符串（失败抛 IllegalStateException） */
    private static String toJson(List<Path> packages) {
        try {
            return JSON.writeValueAsString(packages.stream().map(Path::toString).toList());
        } catch (Exception e) {
            throw new IllegalStateException("packages 序列化失败: " + e.getMessage(), e);
        }
    }

    /**
     * 取消作业：仅 RUNNING/QUEUED 可取消，置为 CANCELED 并记录结束时间。
     * 【改造 2026-11-30】B-04 Runner 接入：RUNNING 时销毁流水线进程树（python 及其
     * CFR/jadx 子进程），Runner 感知进程退出后不再改写 CANCELED 状态。
     * 原代码：仅置 CANCELED，进程继续跑完（取消不生效）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    public void cancel(Long id) {
        ReverseJob job = getById(id);
        String status = job.getStatus();
        if (!ReverseStatus.RUNNING.name().equals(status) && !ReverseStatus.QUEUED.name().equals(status)) {
            throw new IllegalArgumentException("仅 RUNNING/QUEUED 状态可取消，当前状态: " + status);
        }
        jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                .eq("id", id)
                .set("status", ReverseStatus.CANCELED.name())
                .set("finished_at", LocalDateTime.now()));
        // 【新增 2026-11-30】RUNNING 时销毁流水线进程树（QUEUED 时 Runner 感知取消跳过）
        runner.destroyProcess(id);
    }

    /**
     * 重跑作业：置回 QUEUED、进度清零、清除错误信息与结束时间
     * 【改造 2026-11-30】B-04 Runner 接入：置回 QUEUED 后重新提交异步执行。
     * 原代码：仅置回 QUEUED（B-04 接入前无执行方）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    public void rerun(Long id) {
        getById(id);
        // UpdateWrapper 显式 set null：updateById 默认忽略 null 字段，清不掉 error_msg
        jobMapper.update(null, new UpdateWrapper<ReverseJob>()
                .eq("id", id)
                .set("status", ReverseStatus.QUEUED.name())
                .set("progress", 0)
                .set("error_msg", null)
                .set("finished_at", null));
        // 【新增 2026-11-30】重新提交异步执行
        runner.submit(id);
    }

    /**
     * 【新增 2026-12-01】删除历史作业：事务内按 job_id 删除作业及全部关联表记录，
     * 事务提交成功后清理该作业的 workDir 磁盘目录。
     * 功能与原因：原代码无删除能力，历史作业（qa-/verify- 前缀测试作业、失败/取消作业等）
     * 只能取消或重跑，无法从列表清理，作业与 tb_reverse_* 关联数据（回执/产物/类索引/
     * 依赖边/模块分析/工具调用审计/反编译单元）越积越多。新增本端点一次性级联清理。
     * 实现要点：
     * <ul>
     *   <li>作业不存在抛 IllegalArgumentException（Controller 统一转 code=500 明确错误）。</li>
     *   <li>RUNNING/QUEUED 删除前先销毁流水线进程树（{@link ReversePipelineRunner#destroyProcess}，
     *       防止删除后子进程继续写库/写文件；QUEUED 由 run() 入口状态检查跳过，幂等安全）。</li>
     *   <li>关联表 7 张全删（receipt/artifact/unit/class/class_edge/module/tool_call），
     *       表清单以 src/main/resources/sql/reverse/reverse_init.sql 为准逐表核对，不漏表。</li>
     *   <li>workDir 磁盘清理放在事务提交后（afterCommit）：防提交失败但目录已删的数据/文件不一致；
     *       删除前校验目录在配置的 workRoot（agenthub.reverse.work-root）内且不是根目录本身
     *       （防路径逃逸误删根目录或其他目录），只删该作业自己的 workDir；
     *       删除失败仅记 warn 日志不阻断（数据库已清，残留目录不影响功能）。</li>
     * </ul>
     * 原代码：无此方法。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    @Transactional
    public void delete(Long id) {
        ReverseJob job = getById(id);
        // RUNNING 时先销毁流水线进程树（QUEUED 时为空操作，run() 入口状态检查会跳过已删除作业）
        runner.destroyProcess(id);
        // 事务内按 job_id 删除全部关联表（表清单与 reverse_init.sql 一致，含 job_id 可空的 tool_call）
        receiptMapper.delete(new QueryWrapper<ReverseReceipt>().eq("job_id", id));
        artifactMapper.delete(new QueryWrapper<ReverseArtifact>().eq("job_id", id));
        unitMapper.delete(new QueryWrapper<ReverseUnit>().eq("job_id", id));
        classMapper.delete(new QueryWrapper<ReverseClassInfo>().eq("job_id", id));
        edgeMapper.delete(new QueryWrapper<ReverseClassEdge>().eq("job_id", id));
        moduleMapper.delete(new QueryWrapper<ReverseModule>().eq("job_id", id));
        toolCallMapper.delete(new QueryWrapper<ReverseToolCall>().eq("job_id", id));
        jobMapper.deleteById(id);
        log.info("[reverse] 作业已删除(含关联数据): jobId={}, jobNo={}, workDir={}",
                id, job.getJobNo(), job.getWorkDir());
        // 磁盘目录清理注册到事务提交成功后执行（提交失败则不删文件，保持数据/文件一致）
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cleanupWorkDir(job);
                }
            });
        }
    }

    /**
     * 【新增 2026-12-01】清理作业工作目录：删除前校验路径在配置的 workRoot 根目录内
     * （toAbsolutePath+normalize 后 startsWith，防路径逃逸），且不允许等于根目录本身
     * （防误删整个工作区），只删该作业自己的 workDir（Runner 生成的形态为 {workRoot}/{jobNo}）；
     * 逐文件倒序删除（先文件后目录），任一文件删除失败仅记 warn 日志继续（数据库已清，不阻断）。
     * 原代码：无此方法。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private void cleanupWorkDir(ReverseJob job) {
        String workDir = job.getWorkDir();
        if (workDir == null || workDir.isBlank()) {
            return;
        }
        Path dir = Paths.get(workDir).toAbsolutePath().normalize();
        Path root = Paths.get(properties.getWorkRoot()).toAbsolutePath().normalize();
        if (!dir.startsWith(root) || dir.equals(root)) {
            log.warn("[reverse] 作业 workDir 不在配置根目录内，跳过磁盘清理: jobNo={}, workDir={}, workRoot={}",
                    job.getJobNo(), workDir, root);
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.warn("[reverse] 删除工作目录文件失败(不阻断): path={}, 原因: {}", p, e.getMessage());
                }
            });
            log.info("[reverse] 作业工作目录已清理: jobNo={}, workDir={}", job.getJobNo(), dir);
        } catch (IOException e) {
            log.warn("[reverse] 作业工作目录清理失败(不阻断): jobNo={}, workDir={}, 原因: {}",
                    job.getJobNo(), workDir, e.getMessage());
        }
    }

    /**
     * 阶段回执列表：按 stage 执行顺序返回
     * （复用 B-01/B-02 既有 {@link ReverseReceiptMapper#listByJob}，按 id 升序即写入顺序）。
     */
    public List<ReverseReceipt> receipts(Long jobId) {
        getById(jobId);
        return receiptMapper.listByJob(jobId);
    }

    /**
     * 产物列表：previewable 由 kind 是否为 HTML_* 判断
     * （HTML_ARCHIFY/HTML_TREE/HTML_STANDALONE，另含 PREVIEW_PNG，见 ArtifactKind.isPreviewable）。
     * 复用 B-01/B-02 既有 {@link ReverseArtifactMapper#listByJob}。
     * 【修复 2026-12-01】原代码直接返回 mapper 结果，实体无 previewable 字段也未计算，
     * 问题：注释声称「previewable 由 kind 判断」但实现缺失，响应恒无该字段，
     *       前端 ReverseGraphView filter(a => a.previewable) 恒为空，结构图页无法预览
     *       （作业 31 实测 HTML_STANDALONE 1.5MB 已挂载却显示「暂无可预览的结构图」）。
     * 修复：遍历按 {@link ArtifactKind#isPreviewable()} 回填（未知 kind 容错为 false）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    public List<ReverseArtifact> artifacts(Long jobId) {
        getById(jobId);
        List<ReverseArtifact> list = artifactMapper.listByJob(jobId);
        for (ReverseArtifact a : list) {
            try {
                a.setPreviewable(ArtifactKind.valueOf(a.getKind()).isPreviewable());
            } catch (Exception e) {
                a.setPreviewable(false);
            }
        }
        return list;
    }

    /**
     * 作业日志：读作业工作目录下 pipeline.log（B-04 Runner 子进程 stdout/stderr 逐行 tee）
     * 最后 tail 行；无工作目录或日志文件时返回 job.errorMsg 与空列表。
     * 【改造 2026-11-30】B-04 Runner 接入后从作业工作目录读取最后 tail 行。
     * 原代码：返回 job.errorMsg 与空列表占位（B-04 接入前无日志文件）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-30
     */
    public JobLogResponse logs(Long jobId, int tail) {
        ReverseJob job = getById(jobId);
        int capped = Math.min(Math.max(tail, 1), 1000);
        List<String> lines = List.of();
        if (job.getWorkDir() != null && !job.getWorkDir().isBlank()) {
            Path logFile = Paths.get(job.getWorkDir(), "pipeline.log");
            if (Files.isRegularFile(logFile)) {
                try {
                    List<String> all = Files.readAllLines(logFile);
                    lines = all.size() <= capped ? all : all.subList(all.size() - capped, all.size());
                } catch (IOException ignored) {
                    // 日志读取失败不阻断接口，lines 保持空列表
                }
            }
        }
        return new JobLogResponse(job.getErrorMsg(), lines);
    }

    /**
     * 类索引检索：按 name/fqn 模糊匹配（kw 为空时返回前 limit 条），
     * 复用 B-01/B-02 既有 {@link ReverseClassMapper#search} 查询。
     */
    public List<ReverseClassInfo> searchClasses(Long jobId, String kw, Integer limit) {
        getById(jobId);
        int capped = limit == null
                ? CLASS_SEARCH_DEFAULT_LIMIT
                : Math.min(Math.max(limit, 1), CLASS_SEARCH_MAX_LIMIT);
        return classMapper.search(jobId, kw == null ? "" : kw.trim(), capped);
    }

    /**
     * 【新增 2026-12-01】在线查看反编译源码：按类索引 filePath（相对作业 workDir/src-decompiled）
     * 读取文本行，返回不带行号的内容（前端按 startLine 基准编号）。
     * 安全（复用 {@link #cleanupWorkDir} 的 normalize+startsWith 校验模式）：
     * <ul>
     *   <li>resolve+normalize 后必须 startsWith(srcRoot) 且不等于 srcRoot（防 ../ 与绝对路径逃逸）；
     *       resolve 对绝对路径入参直接返回入参本身，同样被 startsWith 拦截；</li>
     *   <li>仅允许文本源码后缀白名单（{@link #SOURCE_VIEW_EXTENSIONS}）；</li>
     *   <li>错误经 {@link SourceAccessException} 返回明确业务错误码，信息只含相对路径，不泄露绝对路径。</li>
     * </ul>
     * 大文件保护：单次最多 {@link #SOURCE_VIEW_MAX_LINES} 行且约 {@link #SOURCE_VIEW_MAX_BYTES} 字节，
     * 超出截断并标记 truncated（约 1MB/5000 行为粗粒度上限，行数上限为主保护）。
     * 原代码：无此方法（此前类检索仅返回 filePath/startLine/endLine，无在线查看能力）。
     * @param filePath 相对 src-decompiled 的文件路径（类索引 ReverseClassInfo.filePath）
     * @param startLine 起始行（1-based，可空=从头）
     * @param endLine 结束行（含，可空=至文件尾或行数上限）
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    public SourceViewResult viewSource(Long jobId, String filePath, Integer startLine, Integer endLine) {
        ReverseJob job = getById(jobId);
        Path root = requireSourceRoot(job);
        if (filePath == null || filePath.isBlank()) {
            throw new SourceAccessException(400, "源码文件路径不能为空");
        }
        String rel = filePath.trim();
        Path target = root.resolve(rel).normalize();
        // 路径逃逸校验：normalize 消解 ../，startsWith(root) 且不等于 root 拦截越界（与 cleanupWorkDir 同款）
        if (!target.startsWith(root) || target.equals(root)) {
            throw new SourceAccessException(403, "非法源码路径（越界或不允许访问）");
        }
        if (!isViewableText(rel)) {
            throw new SourceAccessException(415, "仅支持查看文本源码文件: " + rel);
        }
        if (!Files.isRegularFile(target)) {
            throw new SourceAccessException(404, "源码文件不存在: " + rel);
        }
        long total;
        try {
            total = countLines(target);
        } catch (IOException e) {
            throw new SourceAccessException(500, "读取源码失败: " + rel);
        }
        if (total <= 0) {
            return new SourceViewResult(rel, 0, 1, 0, false, List.of());
        }
        int s = startLine == null ? 1 : Math.max(1, startLine);
        if (s > total) {
            throw new SourceAccessException(400, "startLine 超出文件总行数(" + total + "): " + rel);
        }
        int requestedEnd = endLine == null ? Integer.MAX_VALUE : endLine;
        int e = (int) Math.min(total,
                Math.min((long) s + SOURCE_VIEW_MAX_LINES - 1, Math.max(s, requestedEnd)));
        List<String> lines;
        try {
            lines = readLines(target, s, e);
        } catch (IOException ex) {
            throw new SourceAccessException(500, "读取源码失败: " + rel);
        }
        // 约 1MB 字节保护：按行累计超出即截断（ponytail: 粗粒度字节预算，超长行场景足够；精确分页后续按需）
        long bytes = 0;
        int kept = lines.size();
        for (int i = 0; i < lines.size(); i++) {
            bytes += lines.get(i).getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > SOURCE_VIEW_MAX_BYTES) {
                kept = i;
                break;
            }
        }
        boolean truncated = kept < lines.size();
        if (truncated) {
            lines = lines.subList(0, kept);
            e = s + kept - 1;
        }
        // 行数上限截断或本次未展示到文件尾 → 标记 truncated（前端提示）
        truncated = truncated || (e < total && (endLine == null || requestedEnd > e));
        return new SourceViewResult(rel, total, s, e, truncated, lines);
    }

    /**
     * 【新增 2026-12-01】源码包下载前置校验：作业存在、src-decompiled 目录存在且至少含一个 .java，
     * 返回源码根目录与作业号（zip 命名用）。打包本身由 Controller 以 StreamingResponseBody
     * 流式进行（不落盘临时文件）。
     * 原代码：无此方法（此前产物下载仅支持已登记 artifacts）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    public SourceZipInfo prepareSourceZip(Long jobId) {
        ReverseJob job = getById(jobId);
        Path root = requireSourceRoot(job);
        long count;
        try (Stream<Path> walk = Files.walk(root)) {
            count = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".java"))
                    .count();
        } catch (IOException e) {
            throw new SourceAccessException(500, "扫描反编译源码目录失败: jobNo=" + job.getJobNo());
        }
        if (count == 0) {
            throw new SourceAccessException(404, "该作业反编译源码为空，无可下载内容: jobNo=" + job.getJobNo());
        }
        return new SourceZipInfo(root, job.getJobNo());
    }

    /** 【新增 2026-12-01】源码打包信息：src-decompiled 根目录 + 作业号（zip 文件名用） */
    public record SourceZipInfo(Path srcRoot, String jobNo) {
    }

    /**
     * 【新增 2026-12-01】反编译源码目录树（详情页「项目模块」数据源）：
     * 遍历作业 src-decompiled 目录（复用 {@link #requireSourceRoot} 定位），返回嵌套树，
     * 仅含目录与 .java 文件；目录在前文件在后、各自按名排序（不区分大小写）；
     * 一次性返回整棵树（几百~几千节点 JSON 可接受，不做懒加载）。
     * 安全：路径由服务端从 src-decompiled 根目录遍历生成（不接受外部路径入参），无逃逸风险；
     * 叶子 path 为相对 src-decompiled 的 / 分隔路径，可直接传给 {@link #viewSource} 查看源码。
     * 空数据：src-decompiled 缺失由 requireSourceRoot 抛 404；目录存在但无任何 .java
     * （空树）抛 {@link SourceAccessException}(404)，前端显示「该作业无源码数据，重跑后可用」空态。
     * 原代码：无此方法（此前源码仅能通过类检索行号区间查看，用户反馈不直观）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    public SourceTreeNode sourceTree(Long jobId) {
        ReverseJob job = getById(jobId);
        Path root = requireSourceRoot(job);
        SourceTreeNode tree = buildDirNode(root, "");
        if (tree.getChildren().isEmpty()) {
            throw new SourceAccessException(404, "该作业反编译源码为空(src-decompiled 下无 .java): jobNo=" + job.getJobNo());
        }
        return tree;
    }

    /**
     * 【新增 2026-12-01】递归构建目录树节点：仅保留子目录与 .java 文件；
     * 无任何 .java 后代的空目录剪掉（树里只留可导航到源码的节点），
     * 因此「根节点 children 为空」等价于「整棵树无 .java」。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private SourceTreeNode buildDirNode(Path dir, String relPath) {
        SourceTreeNode node = new SourceTreeNode(
                relPath.isEmpty() ? "src-decompiled" : String.valueOf(dir.getFileName()), relPath, true, new ArrayList<>());
        List<SourceTreeNode> dirs = new ArrayList<>();
        List<SourceTreeNode> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (java.util.Iterator<Path> it = stream.iterator(); it.hasNext(); ) {
                Path p = it.next();
                String name = String.valueOf(p.getFileName());
                String childRel = relPath.isEmpty() ? name : relPath + "/" + name;
                if (Files.isDirectory(p)) {
                    SourceTreeNode childDir = buildDirNode(p, childRel);
                    if (!childDir.getChildren().isEmpty()) {
                        dirs.add(childDir);
                    }
                } else if (Files.isRegularFile(p) && name.toLowerCase().endsWith(".java")) {
                    files.add(new SourceTreeNode(name, childRel, false, new ArrayList<>()));
                }
            }
        } catch (IOException e) {
            // 错误信息只含相对路径，不泄露服务器绝对路径
            throw new SourceAccessException(500, "读取反编译源码目录失败: " + relPath);
        }
        Comparator<SourceTreeNode> byName = Comparator.comparing(SourceTreeNode::getName, String.CASE_INSENSITIVE_ORDER);
        dirs.sort(byName);
        files.sort(byName);
        node.getChildren().addAll(dirs);
        node.getChildren().addAll(files);
        return node;
    }

    /**
     * 【新增 2026-12-01】定位作业反编译源码根目录（workDir/src-decompiled）并校验存在；
     * 无 workDir 或目录缺失抛 {@link SourceAccessException}(404)。
     * 原代码：无此方法。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private Path requireSourceRoot(ReverseJob job) {
        String workDir = job.getWorkDir();
        if (workDir == null || workDir.isBlank()) {
            throw new SourceAccessException(404, "该作业无工作目录（可能已被清理）: jobNo=" + job.getJobNo());
        }
        Path root = Paths.get(workDir, "src-decompiled").toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new SourceAccessException(404, "该作业无反编译源码目录(src-decompiled): jobNo=" + job.getJobNo());
        }
        return root;
    }

    /** 【新增 2026-12-01】源码路径后缀白名单判断（小写比较） */
    private static boolean isViewableText(String path) {
        String lower = path.toLowerCase();
        for (String ext : SOURCE_VIEW_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    /** 【新增 2026-12-01】统计文本文件总行数（逐行流式计数，内容不驻留内存） */
    private static long countLines(Path file) throws IOException {
        try (BufferedReader br = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            long n = 0;
            while (br.readLine() != null) {
                n++;
            }
            return n;
        }
    }

    /** 【新增 2026-12-01】读取 [start,end] 行区间（1-based 含）：跳过 start 前内容，流式读取 */
    private static List<String> readLines(Path file, int start, int end) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            for (int i = 1; i < start && br.readLine() != null; i++) {
                // 跳过 start 之前的行
            }
            String line;
            while (lines.size() < end - start + 1 && (line = br.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    /**
     * 工具调用审计列表：按 created_at 降序（复用 B-01/B-02 既有数据访问）。
     */
    public List<ReverseToolCall> toolCalls(Long jobId) {
        getById(jobId);
        return toolCallMapper.selectList(new QueryWrapper<ReverseToolCall>()
                .eq("job_id", jobId)
                .orderByDesc("created_at"));
    }

    /**
     * 产物详情（不存在抛 IllegalArgumentException）。
     */
    public ReverseArtifact getArtifact(Long id) {
        ReverseArtifact artifact = artifactMapper.selectById(id);
        if (artifact == null) {
            throw new IllegalArgumentException("产物不存在: " + id);
        }
        return artifact;
    }

    /**
     * 解析产物为本地文件：storage=LOCAL 直接读 path；OSS 存储暂未接入
     * （抛 UnsupportedOperationException，下载接口转 501）。
     */
    public Path resolveArtifactFile(ReverseArtifact artifact) {
        if (!"LOCAL".equalsIgnoreCase(artifact.getStorage())) {
            throw new UnsupportedOperationException("OSS 存储产物暂不支持下载: " + artifact.getPath());
        }
        Path file = Paths.get(artifact.getPath());
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("产物文件不存在或已被清理: " + artifact.getPath());
        }
        return file;
    }

    /**
     * 生成产物预览 token：UUID 存内存 ConcurrentHashMap，5 分钟过期（定时清理），返回 token 串。
     */
    public String createPreviewToken(Long artifactId) {
        getArtifact(artifactId);
        String token = UUID.randomUUID().toString().replace("-", "");
        previewTokens.put(token, new PreviewTokenEntry(artifactId, System.currentTimeMillis() + PREVIEW_TOKEN_TTL_MS));
        purgeExpiredPreviewTokens();
        return token;
    }

    /**
     * 校验预览 token：存在且未过期返回对应产物，否则抛 IllegalArgumentException
     * （前端应重新申请 token）。
     */
    public ReverseArtifact resolvePreviewToken(String token) {
        PreviewTokenEntry entry = token == null ? null : previewTokens.get(token);
        if (entry == null) {
            throw new IllegalArgumentException("预览 token 无效或已过期");
        }
        if (entry.expireAtMs() < System.currentTimeMillis()) {
            previewTokens.remove(token);
            throw new IllegalArgumentException("预览 token 无效或已过期");
        }
        return getArtifact(entry.artifactId());
    }

    /**
     * 定时清理过期预览 token（每分钟一次；启动类已标 @EnableScheduling）。
     */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void purgeExpiredPreviewTokens() {
        long now = System.currentTimeMillis();
        previewTokens.entrySet().removeIf(e -> e.getValue().expireAtMs() < now);
    }

    /** 生成作业号：RV + yyyyMMddHHmmss + 3 位序号（同一秒内按已有记录数递增） */
    private String nextJobNo() {
        String prefix = "RV" + JOB_NO_TIME.format(LocalDateTime.now());
        Long count = jobMapper.selectCount(new QueryWrapper<ReverseJob>().likeRight("job_no", prefix));
        return prefix + String.format("%03d", (count == null ? 0L : count) + 1);
    }

    /** 按路径形态推断来源类型：目录=DIR，.tar/.tar.gz/.tgz=TAR，其余=ZIP */
    private static String inferSourceType(Path source) {
        if (Files.isDirectory(source)) {
            return "DIR";
        }
        String lower = String.valueOf(source.getFileName()).toLowerCase();
        return lower.endsWith(".tar") || lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ? "TAR" : "ZIP";
    }

    /** 预览 token 条目：产物 ID + 过期时间戳（毫秒） */
    private record PreviewTokenEntry(Long artifactId, long expireAtMs) {
    }
}
