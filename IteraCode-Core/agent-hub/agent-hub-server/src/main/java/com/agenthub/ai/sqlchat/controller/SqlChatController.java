package com.agenthub.ai.sqlchat.controller;

import com.agenthub.ai.base.common.ApplicationConstant;
import com.agenthub.ai.base.common.BaseResponse;
import com.agenthub.ai.base.common.ErrorCode;
import com.agenthub.ai.base.common.ResultUtils;
import com.agenthub.ai.base.exception.BusinessException;
import com.agenthub.ai.sqlchat.dto.SqlChatExecuteRequest;
import com.agenthub.ai.sqlchat.dto.SqlChatStreamRequest;
import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.agenthub.ai.sqlchat.service.SqlChatDatasourceService;
import com.agenthub.ai.sqlchat.service.SqlChatJdbcService;
import com.agenthub.ai.sqlchat.service.SqlChatModelCatalogService;
import com.agenthub.ai.sqlchat.service.SqlChatNl2SqlService;
import com.agenthub.ai.sqlchat.service.SqlChatSqlValidator;
import com.agenthub.ai.sqlchat.service.SqlChatTaskStore;
import com.agenthub.ai.sqlchat.vo.SqlChatExecuteVO;
import com.agenthub.ai.sqlchat.vo.SqlChatModelCatalogVO;
import com.agenthub.ai.sqlchat.vo.SqlChatTaskVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * ChatSQL 对话接口：自然语言生成 SQL（SSE） + 执行取数。
 *
 * <p>数据源管理见 {@link SqlChatDatasourceController}。</p>
 *
 * <p>注意 SSE 端点用 {@code EventSource} 建连，无法携带自定义请求头；当前工程的
 * {@code JwtTokenUserInterceptor} 实际恒放行，所以无需额外加白名单。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/sqlchat")
public class SqlChatController {

    /** 单次执行返回行数上限，防止误查大表把内存打满 */
    private static final int MAX_ROWS_LIMIT = 5000;
    private static final int DEFAULT_MAX_ROWS = 500;

    private final SqlChatNl2SqlService nl2SqlService;
    private final SqlChatDatasourceService datasourceService;
    private final SqlChatSqlValidator validator;
    private final SqlChatJdbcService jdbcService;
    private final SqlChatTaskStore taskStore;
    private final SqlChatModelCatalogService modelCatalogService;

    public SqlChatController(SqlChatNl2SqlService nl2SqlService,
                             SqlChatDatasourceService datasourceService,
                             SqlChatSqlValidator validator,
                             SqlChatJdbcService jdbcService,
                             SqlChatTaskStore taskStore,
                             SqlChatModelCatalogService modelCatalogService) {
        this.nl2SqlService = nl2SqlService;
        this.datasourceService = datasourceService;
        this.validator = validator;
        this.jdbcService = jdbcService;
        this.taskStore = taskStore;
        this.modelCatalogService = modelCatalogService;
    }

    /**
     * 自然语言 → SQL，SSE 推流。
     *
     * <p>{@code taskId} 由前端生成：同一个 id 再次建连即「续接」——重放已产生的事件再继续推实时事件，
     * 因此刷新/重开页面不会丢任务。断开连接也不会中止生成，要停止请调 {@code /task/{taskId}/cancel}。</p>
     *
     * <p>参数与前端 {@code buildStreamUrl()} 一一对应。</p>
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam String taskId,
                             @RequestParam Long datasourceId,
                             @RequestParam String question,
                             @RequestParam(required = false) String sessionId,
                             @RequestParam(required = false) String model,
                             @RequestParam(required = false) Boolean autoExecute,
                             @RequestParam(required = false) String tables,
                             @RequestParam(required = false) String databases) {
        SqlChatStreamRequest req = new SqlChatStreamRequest();
        req.setTaskId(taskId);
        req.setDatasourceId(datasourceId);
        req.setQuestion(question);
        req.setSessionId(sessionId);
        req.setModel(model);
        req.setAutoExecute(autoExecute);
        req.setTables(tables);
        req.setDatabases(databases);
        return nl2SqlService.stream(req);
    }

    /**
     * 按会话列出历史任务（含事件数组），前端据此重建整段对话。
     */
    @GetMapping("/tasks")
    public BaseResponse<List<SqlChatTaskVO>> tasks(@RequestParam String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "sessionId 不能为空");
        }
        return ResultUtils.success(taskStore.listBySession(sessionId));
    }

    /**
     * 删除任务（前端「重新生成」先删再建，避免旧事件被重放）。
     */
    @DeleteMapping("/task/{taskId}")
    public BaseResponse<Boolean> deleteTask(@PathVariable String taskId) {
        return ResultUtils.success(taskStore.delete(taskId));
    }

    /**
     * 停止一次生成。
     *
     * <p>为什么单独开接口：任务已经与连接解耦（断开不再中止），停不下来就等于无法停止。</p>
     */
    @PostMapping("/task/{taskId}/cancel")
    public BaseResponse<Boolean> cancelTask(@PathVariable String taskId) {
        return ResultUtils.success(nl2SqlService.cancel(taskId));
    }

    /**
     * 可用对话模型目录（Bean 名 + 底层模型 + 温度）。
     *
     * <p>不要用 {@code /chat2/models} 填 ChatSQL 的模型下拉：那个接口给的是 ollama 模型名，
     * 而 {@code /stream?model=} 要的是 Bean 名，选什么都匹配不上、只会静默回退默认模型。</p>
     *
     * <p>返回的条目**已按可用性过滤**（Bean 未注册 / ollama 未安装 / 云端 key 是占位符的都剔除），
     * 见 {@link SqlChatModelCatalogService}。</p>
     */
    @GetMapping("/models")
    public BaseResponse<SqlChatModelCatalogVO> models() {
        return ResultUtils.success(modelCatalogService.catalog());
    }

    /**
     * 执行 SQL 并返回结果集。
     *
     * <p><b>这里是只读的最后一道闸</b>：不信任前端是否禁用过按钮，服务端强制再过一次
     * {@link SqlChatSqlValidator}，非只读语句直接拒绝。</p>
     */
    @PostMapping("/execute")
    public BaseResponse<SqlChatExecuteVO> execute(@RequestBody SqlChatExecuteRequest req) {
        if (req == null || req.getDatasourceId() == null) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "datasourceId 不能为空");
        }
        if (req.getSql() == null || req.getSql().isBlank()) {
            throw new BusinessException(ErrorCode.PARAMS_ERROR, "sql 不能为空");
        }
        // 执行边界也做一次 catalog 前缀纠正：走这条路的除了刚生成的 SQL，还有
        // 库里存着的历史任务（卡在旧记录上的用户点「执行」发过来的就是旧的那份）
        // 以及用户手改过的 SQL——只补生成阶段救不了它们。
        String sql = SqlChatNl2SqlService.stripInvalidCatalogPrefix(req.getSql());
        SqlChatSqlValidator.Result result = validator.validate(sql);
        if (!result.readOnly()) {
            throw new BusinessException(ErrorCode.FORBIDDEN_ERROR, "只读校验未通过：" + result.reason());
        }
        SqlChatDatasource ds = datasourceService.requireById(req.getDatasourceId());

        int maxRows = req.getMaxRows() == null ? DEFAULT_MAX_ROWS : req.getMaxRows();
        maxRows = Math.max(1, Math.min(maxRows, MAX_ROWS_LIMIT));
        return ResultUtils.success(jdbcService.execute(ds, sql, maxRows));
    }
}
