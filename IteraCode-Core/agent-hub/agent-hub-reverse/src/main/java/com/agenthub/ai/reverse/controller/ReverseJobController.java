package com.agenthub.ai.reverse.controller;

import com.agenthub.ai.reverse.agent.ReverseAgentService;
import com.agenthub.ai.reverse.common.ApiResponse;
import com.agenthub.ai.reverse.dto.ChatRequest;
import com.agenthub.ai.reverse.dto.JobCreateRequest;
import com.agenthub.ai.reverse.dto.JobLogResponse;
import com.agenthub.ai.reverse.dto.ReverseChatResult;
import com.agenthub.ai.reverse.dto.ReverseModelInfo;
import com.agenthub.ai.reverse.dto.SourceBrowseResult;
import com.agenthub.ai.reverse.entity.ReverseArtifact;
import com.agenthub.ai.reverse.entity.ReverseClassInfo;
import com.agenthub.ai.reverse.entity.ReverseJob;
import com.agenthub.ai.reverse.entity.ReverseReceipt;
import com.agenthub.ai.reverse.entity.ReverseToolCall;
import com.agenthub.ai.reverse.service.ReverseJobService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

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
 *   <li>GET  /jobs/{id}/receipts 阶段回执（按 stage 顺序）</li>
 *   <li>GET  /jobs/{id}/artifacts 产物列表（previewable=kind 为 HTML_* 判断）</li>
 *   <li>GET  /jobs/{id}/logs?tail=20 作业日志（B-04 接入前返回 errorMsg+空列表）</li>
 *   <li>GET  /jobs/{id}/classes?kw=&amp;limit= 类索引检索（name/fqn like）</li>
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
     */
    @GetMapping("/artifacts/preview/{token}")
    public ResponseEntity<Resource> previewByToken(@PathVariable String token) {
        return artifactFileResponse(() -> jobService.resolveArtifactFile(jobService.resolvePreviewToken(token)));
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
     * 业务校验失败统一转 ApiResponse（code=500，msg 带原因，前端 unwrap 判断 code）。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse<Void> handleIllegalArgument(IllegalArgumentException e) {
        return new ApiResponse<>(500, null, e.getMessage());
    }

    /** 统一文件流响应：404=产物/文件不存在，501=OSS 暂不支持；Content-Disposition 附件名 */
    private ResponseEntity<Resource> artifactFileResponse(Supplier<Path> resolver) {
        try {
            Path file = resolver.get();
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
