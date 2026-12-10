package com.agenthub.ai.reverse.controller;

import com.agenthub.ai.reverse.agent.ReverseAgentService;
import com.agenthub.ai.reverse.common.ApiResponse;
// 【新增 2026-12-01】源码查看/下载业务拒绝异常（路径越界/文件缺失 → 明确错误码，不走裸 500）
import com.agenthub.ai.reverse.common.SourceAccessException;
import com.agenthub.ai.reverse.dto.ChatRequest;
import com.agenthub.ai.reverse.dto.JobCreateRequest;
import com.agenthub.ai.reverse.dto.JobLogResponse;
import com.agenthub.ai.reverse.dto.ReverseChatResult;
import com.agenthub.ai.reverse.dto.ReverseModelInfo;
import com.agenthub.ai.reverse.dto.SourceBrowseResult;
// 【新增 2026-12-01】源码查看响应体（行内容+行号区间+截断标记）
import com.agenthub.ai.reverse.dto.SourceViewResult;
// 【新增 2026-12-01】源码目录树节点（详情页「项目模块」数据源）
import com.agenthub.ai.reverse.dto.SourceTreeNode;
import com.agenthub.ai.reverse.entity.ReverseArtifact;
import com.agenthub.ai.reverse.entity.ReverseClassInfo;
import com.agenthub.ai.reverse.entity.ReverseJob;
import com.agenthub.ai.reverse.entity.ReverseReceipt;
import com.agenthub.ai.reverse.entity.ReverseToolCall;
import com.agenthub.ai.reverse.service.ReverseJobService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
// 【新增 2026-12-01】删除作业端点需要 @DeleteMapping
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
// 【新增 2026-12-08】逆向问答 SSE 流式端点
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URLEncoder;
// 【新增 2026-12-01】zip 打包 walk 内 lambda 需要把 IOException 转未受检异常抛出
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
// 【新增 2026-12-01】源码包下载需要 zip 打包与目录遍历
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
// 【新增 2026-12-01】源码包流式响应（不落盘临时文件）
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 逆向工程 API 控制器（前缀 /api/v1/reverse），接口清单：
 * <ol>
 *   <li>GET  /jobs?name=&amp;status=&amp;pageNum=&amp;pageSize= 分页+筛选查询作业（created_at 降序）</li>
 *   <li>GET  /jobs/{id} 作业详情</li>
 *   <li>GET  /source/browse?path= 浏览白名单来源目录（【新增 2026-11-24】前端浏览选择器数据源）</li>
 *   <li>POST /jobs 创建作业（body: name/sourceType/sourcePath/packages/authorized/options；
 *       【适配 2026-11-24】返回作业列表，勾选包/超 batch-size 自动分批）</li>
 *   <li>POST /jobs/{id}/cancel 取消作业（仅 RUNNING/QUEUED）</li>
 *   <li>POST /jobs/{id}/rerun 重跑作业</li>
 *   <li>DELETE /jobs/{id} 删除作业（【新增 2026-12-01】级联删除全部关联表数据+清理 workDir）</li>
 *   <li>GET  /jobs/{id}/receipts 阶段回执（按 stage 顺序）</li>
 *   <li>GET  /jobs/{id}/artifacts 产物列表（previewable=kind 为 HTML_* 判断）</li>
 *   <li>GET  /jobs/{id}/logs?tail=20 作业日志（B-04 接入前返回 errorMsg+空列表）</li>
 *   <li>GET  /jobs/{id}/classes?kw=&amp;limit= 类索引检索（name/fqn like）</li>
 *   <li>GET  /jobs/{id}/source?path=&amp;startLine=&amp;endLine= 在线查看反编译源码
 *       （【新增 2026-12-01】normalize+startsWith 防路径逃逸，约 1MB/5000 行截断）</li>
 *   <li>GET  /jobs/{id}/source/tree 反编译源码目录树（【新增 2026-12-01】详情页「项目模块」
 *       el-tree 数据源，仅目录+.java，一次性整树返回）</li>
 *   <li>GET  /jobs/{id}/source/download 反编译源码包 zip 流式下载
 *       （【新增 2026-12-01】StreamingResponseBody 不落盘临时文件）</li>
 *   <li>GET  /jobs/{id}/tool-calls 工具调用审计（created_at 降序）</li>
 *   <li>GET  /artifacts/{id}/download 产物下载文件流（OSS 返回 501）</li>
 *   <li>POST /artifacts/{id}/preview-token 生成预览 token（5 分钟过期）；
 *       GET /artifacts/preview/{token} 凭 token 取同一文件流</li>
 *   <li>POST /chat 逆向结构问答（委托 ReverseAgentService.ask）</li>
 * </ol>
 *
 * <p>响应体统一 {@link ApiResponse}（code/data/msg，与 server BaseResponse 结构一致，
 * 成功 code=0，前端 unwrap 取 data）；download/preview 两个文件流接口直接返回二进制流。</p>
 * <p>业务逻辑在 {@link ReverseJobService}，复用 B-01/B-02 既有数据访问（entity/mapper）。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-24
 */
// 【新增 2026-12-08】@Slf4j：流式端点 sendSse/异常路径需要 log（原类无日志器）
@Slf4j
@RestController
@RequestMapping("/api/v1/reverse")
@ConditionalOnProperty(prefix = "agenthub.reverse", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class ReverseJobController {

    private final ReverseJobService jobService;
    private final ReverseAgentService agentService;

    public ReverseJobController(ReverseJobService jobService, ReverseAgentService agentService) {
        this.jobService = jobService;
        this.agentService = agentService;
    }

    /**
     * 分页查询逆向作业：name 模糊筛选、status 精确筛选，按 createdAt 降序。
     * 【适配 2026-11-24】新增可选 sourcePath 前缀筛选（问答页按工作目录匹配该目录作业）。
     * 原代码：无 sourcePath 参数（此前只能按 name/status 筛选）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    @GetMapping("/jobs")
    public ApiResponse<Page<ReverseJob>> listJobs(@RequestParam(required = false) String name,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String sourcePath,
                                                  @RequestParam(defaultValue = "1") long pageNum,
                                                  @RequestParam(defaultValue = "10") long pageSize) {
        return new ApiResponse<>(0, jobService.page(name, status, sourcePath, pageNum, pageSize), "ok");
    }

    /**
     * 【新增 2026-11-24】列出可选对话模型（问答页模型下拉数据源）。
     * 功能：返回 server LLMConfig 已注册的对话模型列表，含 primary 标记与本地 Ollama
     * 实际可用性比对（本地未拉取的模型 available=false，前端禁用该选项）。
     * 原代码：无此端点（此前问答固定 primary 模型）。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    @GetMapping("/models")
    public ApiResponse<List<ReverseModelInfo>> listModels() {
        return new ApiResponse<>(0, agentService.listModels(), "ok");
    }

    /**
     * 作业详情。
     */
    @GetMapping("/jobs/{id}")
    public ApiResponse<ReverseJob> getJob(@PathVariable Long id) {
        return new ApiResponse<>(0, jobService.getById(id), "ok");
    }

    /**
     * 【新增 2026-11-24】浏览来源目录（前端"浏览选择"对话框数据源）。
     * 功能：path 空 → 列本地盘符（File.listRoots()，如 C:\、D:\）；path 非空 → 列该目录下子目录与包文件。
     * 【改造 2026-11-24】去掉 allowedSourceRoots 白名单校验，本地任意存在目录可浏览
     * （决策背景：用户是系统所有者，本地部署内部使用，明确拍板去掉白名单限制 2026-11-24）。
     * 原代码：无此端点（此前前端只能手输来源路径）。
     * @param path 要浏览的目录绝对路径，可空
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    @GetMapping("/source/browse")
    public ApiResponse<SourceBrowseResult> browseSource(@RequestParam(required = false) String path) {
        return new ApiResponse<>(0, jobService.browse(path), "ok");
    }

    /**
     * 创建逆向作业：校验 authorized=true 且 sourcePath 存在（目录或文件均可），
     * 入库 status=QUEUED、progress=0。
     * 【改造 2026-11-24】去掉 allowedSourceRoots 白名单校验（决策背景：用户是系统所有者，
     * 本地部署内部使用，明确拍板去掉白名单限制 2026-11-24）。
     * 【适配 2026-11-24】返回类型由单条改为列表（勾选包/目录包数超 batch-size 时拆多条作业）。
     * 原代码：public ApiResponse&lt;ReverseJob&gt; createJob(...) { return new ApiResponse&lt;&gt;(0, jobService.create(req), "ok"); }
     * 问题：create 已支持分批返回多条作业，单条返回类型会丢失其余批次。
     * 流水线 Runner（B-04）接入后由状态机调度执行，当前仅入库排队。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    @PostMapping("/jobs")
    public ApiResponse<List<ReverseJob>> createJob(@RequestBody JobCreateRequest req) {
        return new ApiResponse<>(0, jobService.create(req), "ok");
    }

    /**
     * 取消作业：仅 RUNNING/QUEUED 可取消，置为 CANCELED。
     */
    @PostMapping("/jobs/{id}/cancel")
    public ApiResponse<Void> cancelJob(@PathVariable Long id) {
        jobService.cancel(id);
        return new ApiResponse<>(0, null, "ok");
    }

    /**
     * 重跑作业：置回 QUEUED、进度清零、清除错误信息（B-04 Runner 接入后重新调度执行）。
     */
    @PostMapping("/jobs/{id}/rerun")
    public ApiResponse<Void> rerunJob(@PathVariable Long id) {
        jobService.rerun(id);
        return new ApiResponse<>(0, null, "ok");
    }

    /**
     * 【新增 2026-12-01】删除历史作业：事务内删除作业及全部 tb_reverse_* 关联表数据
     * （回执/产物/反编译单元/类索引/类依赖边/LLM 模块分析/工具调用审计），
     * 事务提交后清理该作业 workDir 磁盘目录（路径安全校验，删除失败不阻断）。
     * 新增原因：原代码无删除端点（原代码：无此方法），历史作业无法从列表清理，
     * 前端作业列表需要「删除」按钮清理 qa-/verify- 测试作业与失败/取消作业。
     * 作业不存在时由 {@link ReverseJobService#getById} 抛 IllegalArgumentException，
     * 经本类异常处理器返回 code=500「作业不存在: {id}」（前端 unwrap 显示真实错误）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    @DeleteMapping("/jobs/{id}")
    public ApiResponse<Void> deleteJob(@PathVariable Long id) {
        jobService.delete(id);
        return new ApiResponse<>(0, null, "ok");
    }

    /**
     * 阶段回执列表：按 stage 执行顺序返回（复用 B-01/B-02 既有 listByJob 查询）。
     */
    @GetMapping("/jobs/{id}/receipts")
    public ApiResponse<List<ReverseReceipt>> receipts(@PathVariable Long id) {
        return new ApiResponse<>(0, jobService.receipts(id), "ok");
    }

    /**
     * 产物列表：previewable 由 kind 是否为 HTML_* 判断（见 ArtifactKind.isPreviewable）。
     */
    @GetMapping("/jobs/{id}/artifacts")
    public ApiResponse<List<ReverseArtifact>> artifacts(@PathVariable Long id) {
        return new ApiResponse<>(0, jobService.artifacts(id), "ok");
    }

    /**
     * 作业日志：当前阶段无日志文件（流水线 Runner（B-04）接入后从作业工作目录读取
     * 最后 tail 行），现阶段返回 job.errorMsg 与空列表占位。
     */
    @GetMapping("/jobs/{id}/logs")
    public ApiResponse<JobLogResponse> logs(@PathVariable Long id,
                                            @RequestParam(defaultValue = "20") int tail) {
        return new ApiResponse<>(0, jobService.logs(id, tail), "ok");
    }

    /**
     * 类索引检索：按 name/fqn 模糊匹配（复用 B-01/B-02 既有 search 查询）。
     */
    @GetMapping("/jobs/{id}/classes")
    public ApiResponse<List<ReverseClassInfo>> searchClasses(@PathVariable Long id,
                                                             @RequestParam(required = false) String kw,
                                                             @RequestParam(defaultValue = "50") Integer limit) {
        return new ApiResponse<>(0, jobService.searchClasses(id, kw, limit), "ok");
    }

    /**
     * 【新增 2026-12-01】在线查看反编译源码：GET /jobs/{id}/source?path=&amp;startLine=&amp;endLine=。
     * path 为类索引返回的 filePath（相对作业 workDir/src-decompiled）；安全校验
     * （normalize+startsWith 防路径逃逸）、文本后缀白名单、约 1MB/5000 行截断标记 truncated
     * 见 {@link ReverseJobService#viewSource}；业务拒绝（越界 403/不存在 404/类型 415）
     * 经 {@link #handleSourceAccess} 转明确错误码，不走未捕获 500 泄露绝对路径。
     * 原代码：无此端点（此前类检索仅返回 filePath/行号区间，无法在线查看源码）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    @GetMapping("/jobs/{id}/source")
    public ApiResponse<SourceViewResult> viewSource(@PathVariable Long id,
                                                    @RequestParam String path,
                                                    @RequestParam(required = false) Integer startLine,
                                                    @RequestParam(required = false) Integer endLine) {
        return new ApiResponse<>(0, jobService.viewSource(id, path, startLine, endLine), "ok");
    }

    /**
     * 【新增 2026-12-01】反编译源码目录树：GET /jobs/{id}/source/tree。
     * 遍历作业 src-decompiled 返回嵌套树（仅目录+.java，节点含 name/相对路径/dir/children，
     * 一次性整树返回），详情页「项目模块」el-tree 数据源；叶子 path 可直接传
     * GET /jobs/{id}/source 的 path 参数查看源码（链路贯通）。
     * src-decompiled 缺失/为空由 {@link ReverseJobService#sourceTree} 抛
     * {@link SourceAccessException}(404) 经 {@link #handleSourceAccess} 返回明确错误码
     * （前端显示「该作业无源码数据，重跑后可用」空态）。
     * 原代码：无此端点（此前源码仅能通过类检索行号区间查看，无目录树形态）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    @GetMapping("/jobs/{id}/source/tree")
    public ApiResponse<SourceTreeNode> sourceTree(@PathVariable Long id) {
        return new ApiResponse<>(0, jobService.sourceTree(id), "ok");
    }

    /**
     * 【新增 2026-12-01】反编译源码包下载：GET /jobs/{id}/source/download → zip 文件流。
     * StreamingResponseBody 流式打包 src-decompiled 下全部 .java（保留相对路径，
     * ZipEntry 用 / 分隔兼容 zip 规范），边读边写不落盘临时文件；
     * src-decompiled 缺失或无 .java 时由 {@link ReverseJobService#prepareSourceZip}
     * 抛 {@link SourceAccessException}(404) 返回明确错误。
     * 原代码：无此端点（此前产物下载仅支持已登记 artifacts，源码目录无法整包导出）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    @GetMapping("/jobs/{id}/source/download")
    public ResponseEntity<StreamingResponseBody> downloadSource(@PathVariable Long id) {
        ReverseJobService.SourceZipInfo info = jobService.prepareSourceZip(id);
        String filename = URLEncoder.encode(info.jobNo() + "-src-decompiled.zip", StandardCharsets.UTF_8)
                .replace("+", "%20");
        StreamingResponseBody body = out -> {
            try (ZipOutputStream zos = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                try (Stream<Path> walk = Files.walk(info.srcRoot())) {
                    walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".java"))
                            .sorted()
                            .forEach(p -> {
                                try {
                                    // ZipEntry 名称按 zip 规范用 / 分隔（Windows relativize 产生 \，须替换）
                                    zos.putNextEntry(new ZipEntry(
                                            info.srcRoot().relativize(p).toString().replace('\\', '/')));
                                    Files.copy(p, zos);
                                    zos.closeEntry();
                                } catch (IOException e) {
                                    throw new UncheckedIOException("打包源码文件失败: " + p, e);
                                }
                            });
                }
            }
        };
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(body);
    }

    /**
     * 工具调用审计列表：按 created_at 降序。
     */
    @GetMapping("/jobs/{id}/tool-calls")
    public ApiResponse<List<ReverseToolCall>> toolCalls(@PathVariable Long id) {
        return new ApiResponse<>(0, jobService.toolCalls(id), "ok");
    }

    /**
     * 产物下载：storage=LOCAL 读 path 返回文件流（Content-Disposition 附件名）；
     * OSS 存储暂未接入返回 501（待对象存储接入后实现）。
     */
    @GetMapping("/artifacts/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable Long id) {
        return artifactFileResponse(() -> jobService.resolveArtifactFile(jobService.getArtifact(id)));
    }

    /**
     * 生成产物预览 token：UUID 存内存表，5 分钟过期（定时清理），返回 {token}。
     */
    @PostMapping("/artifacts/{id}/preview-token")
    public ApiResponse<Map<String, String>> createPreviewToken(@PathVariable Long id) {
        return new ApiResponse<>(0, Map.of("token", jobService.createPreviewToken(id)), "ok");
    }

    /**
     * 凭预览 token 下载文件流：token 校验通过后与 download 相同（附件流）。
     * 【适配 2026-12-01】HTML 产物（结构图单文件）改返回 text/html 且不带附件头：
     * octet-stream+attachment 会让前端结构图页的 preview-token iframe 触发下载而非渲染，
     * 无法满足"结构图页直接预览"；download 端点行为不变。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    @GetMapping("/artifacts/preview/{token}")
    public ResponseEntity<Resource> previewByToken(@PathVariable String token) {
        return artifactFileResponse(
                () -> jobService.resolveArtifactFile(jobService.resolvePreviewToken(token)), true);
    }

    /**
     * 逆向结构问答：按约定签名调用 {@link ReverseAgentService#ask(Long, String, String)}，
     * 返回 ReverseChatResult（content/toolCalls/insufficientEvidence/model）。
     * 【适配 2026-11-24】透传可选 model 参数（空=主模型；指定模型不可用时服务端回退并说明）。
     * 原代码：agentService.ask(req.getJobId(), req.getQuestion())，固定主模型。
     * @author niezhuangzhuang
     * 更新时间 2026-11-24
     */
    @PostMapping("/chat")
    public ApiResponse<ReverseChatResult> chat(@RequestBody ChatRequest req) {
        if (req == null || req.getJobId() == null
                || req.getQuestion() == null || req.getQuestion().isBlank()) {
            throw new IllegalArgumentException("jobId 与 question 不能为空");
        }
        return new ApiResponse<>(0, agentService.ask(req.getJobId(), req.getQuestion(), req.getModel()), "ok");
    }

    /**
     * 【新增 2026-12-08】逆向问答 SSE 流式端点：POST /chat/stream（body 与 /chat 相同）。
     * 功能：参照 /chat2/stream 的 SSE 模式，事件序列：
     * <ol>
     *   <li>{@code session} — 会话开始 {jobId, model}；</li>
     *   <li>{@code tool} — 每次工具调用完成实时推送 {toolName, argsJson, resultRows, elapsedMs}
     *       （复用 ReverseAgentTools 的 ThreadLocal 实时回调，见 ReverseAgentService.ask 4 参重载）；</li>
     *   <li>{@code content} — 最终回答分块推送 {text}（打字机渐进）；</li>
     *   <li>{@code done} — 结束 {toolCalls, insufficientEvidence, model}（完整元数据，与同步
     *       /chat 返回体字段一致）；</li>
     *   <li>{@code error} — 问答链路异常 {message}（ask 内部已兜底，正常不触发）。</li>
     * </ol>
     * 实现说明（如实声明）：最终回答为「工具阶段真事件 + 回答分块模拟流式」——Spring AI
     * stream() 与 @Tool 工具调用循环组合在 OpenAI 兼容网关上的流式兼容性未经验证，为不破坏
     * 既有防编造/审计/回退机制采用降级方案：工具调用事件为真实实时推送，回答按固定长度切块
     * （每块 {@link #STREAM_CHUNK} 字符、间隔 {@link #STREAM_DELAY_MS} ms）模拟打字机渐进。
     * 复用 {@link ReverseAgentService#ask} 现有逻辑（网络 API 优先+回退本地），同步端点
     * /chat 保留不变（兼容）。
     * 原代码：无此端点（逆向问答仅同步 POST /chat，前端等全部生成完才一次性显示）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-08
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody ChatRequest req) {
        if (req == null || req.getJobId() == null
                || req.getQuestion() == null || req.getQuestion().isBlank()) {
            throw new IllegalArgumentException("jobId 与 question 不能为空");
        }
        Long jobId = req.getJobId();
        String question = req.getQuestion();
        String model = req.getModel();
        // timeout=0：不设超时（问答含多轮工具调用，耗时不可预估；客户端断开由容器回调终止）
        SseEmitter emitter = new SseEmitter(0L);
        CompletableFuture.runAsync(() -> {
            try {
                sendSse(emitter, "session", toJson(Map.of("jobId", jobId, "model", model == null ? "" : model)));
            } catch (Exception ignored) {
            }
            ReverseChatResult result;
            try {
                result = agentService.ask(jobId, question, model, call ->
                        sendSse(emitter, "tool", toJson(Map.of(
                                "toolName", call.getToolName() == null ? "" : call.getToolName(),
                                "argsJson", call.getArgsJson() == null ? "" : call.getArgsJson(),
                                "resultRows", call.getResultRows() == null ? 0 : call.getResultRows(),
                                "elapsedMs", call.getElapsedMs() == null ? 0 : call.getElapsedMs()))));
            } catch (Exception e) {
                log.warn("逆向流式问答失败: jobId={}", jobId, e);
                sendSse(emitter, "error", toJson(Map.of("message",
                        "问答失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()))));
                emitter.complete();
                return;
            }
            // 回答分块渐进推送（打字机效果；见方法注释的降级说明）
            String content = result.getContent() == null ? "" : result.getContent();
            for (int i = 0; i < content.length(); i += STREAM_CHUNK) {
                sendSse(emitter, "content", toJson(Map.of("text",
                        content.substring(i, Math.min(content.length(), i + STREAM_CHUNK)))));
                try {
                    Thread.sleep(STREAM_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            sendSse(emitter, "done", toJson(Map.of(
                    "toolCalls", result.getToolCalls() == null ? List.of() : result.getToolCalls(),
                    "insufficientEvidence", result.isInsufficientEvidence(),
                    "model", result.getModel() == null ? "" : result.getModel())));
            emitter.complete();
        });
        return emitter;
    }

    /** 【新增 2026-12-08】回答分块大小（字符）：打字机粒度 */
    private static final int STREAM_CHUNK = 12;

    /** 【新增 2026-12-08】分块推送间隔（ms）：与块大小配合控制渐进速度 */
    private static final int STREAM_DELAY_MS = 25;

    /** 【新增 2026-12-08】SSE 事件发送（客户端断开等 IOException 吞掉，由 complete 收尾） */
    private void sendSse(SseEmitter emitter, String event, String data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (Exception e) {
            log.debug("SSE 事件发送失败（客户端可能已断开）: event={}", event);
        }
    }

    /** 【新增 2026-12-08】SSE data JSON 序列化器：注册 JavaTimeModule 支持 LocalDateTime
     * （ReverseToolCall.createdAt；不注册则 done 事件序列化失败退化为 toString 非法 JSON） */
    private static final ObjectMapper SSE_JSON = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

    /** 【新增 2026-12-08】SSE data JSON 序列化；失败退化为引号包裹的转义字符串 */
    private static String toJson(Object o) {
        try {
            return SSE_JSON.writeValueAsString(o);
        } catch (Exception e) {
            return "\"" + String.valueOf(o).replace("\"", "'") + "\"";
        }
    }

    /**
     * 业务校验失败统一转 ApiResponse（code=500，msg 带原因，前端 unwrap 判断 code）。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse<Void> handleIllegalArgument(IllegalArgumentException e) {
        return new ApiResponse<>(500, null, e.getMessage());
    }

    /**
     * 【新增 2026-12-01】源码查看/下载业务拒绝统一转 ApiResponse：携带明确业务错误码
     * （400 参数缺失 / 403 路径越界 / 404 文件或目录不存在 / 415 类型不支持），msg 带原因。
     * 新增原因：路径越界等安全拒绝不能走未捕获 500（泄露堆栈/绝对路径），受控返回。
     * 原代码：无此处理器（此前无源码查看/下载端点）。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    @ExceptionHandler(SourceAccessException.class)
    public ApiResponse<Void> handleSourceAccess(SourceAccessException e) {
        return new ApiResponse<>(e.getCode(), null, e.getMessage());
    }

    /** 统一文件流响应：404=产物/文件不存在，501=OSS 暂不支持；Content-Disposition 附件名 */
    private ResponseEntity<Resource> artifactFileResponse(Supplier<Path> resolver) {
        return artifactFileResponse(resolver, false);
    }

    /**
     * 【重载 2026-12-01】inline=true 且文件为 .html 时返回 text/html 无附件头
     * （预览 iframe 渲染必需）；其余文件与 inline=false 均保持原附件流行为。
     * @author niezhuangzhuang
     * 更新时间 2026-12-01
     */
    private ResponseEntity<Resource> artifactFileResponse(Supplier<Path> resolver, boolean inline) {
        try {
            Path file = resolver.get();
            if (inline && file.getFileName().toString().toLowerCase().endsWith(".html")) {
                return ResponseEntity.ok()
                        .contentType(MediaType.TEXT_HTML)
                        .body(new FileSystemResource(file));
            }
            String filename = URLEncoder.encode(file.getFileName().toString(), StandardCharsets.UTF_8)
                    .replace("+", "%20");
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename)
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .body(new FileSystemResource(file));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        } catch (UnsupportedOperationException e) {
            // OSS 存储暂未接入，返回 501 Not Implemented
            return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED).build();
        }
    }
}
