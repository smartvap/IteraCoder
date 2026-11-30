package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.sqlchat.dto.SqlChatStreamRequest;
import com.agenthub.ai.sqlchat.entity.SqlChatTask;
import com.agenthub.ai.sqlchat.mapper.SqlChatTaskMapper;
import com.agenthub.ai.sqlchat.vo.SqlChatTaskVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * ChatSQL 问答任务仓库：在跑任务的内存注册表 + 事件重放 + 落库。
 *
 * <p>要解决的问题：原实现把「生成任务的存活」绑在 SSE 连接上——客户端一断开（刷新/关页）就 abort，
 * 而前端的状态又只存在 localStorage，于是重开页面既看不到进度也拿不回结果。</p>
 *
 * <p>现在改成：任务与连接解耦。客户端断开只是「少了一个订阅者」，生成继续跑完并落库；
 * 客户端带着同一个 {@code taskId} 回来时，先把已有事件重放一遍，再接着收实时事件。</p>
 *
 * <p>ponytail: 事件广播与重放都在任务对象上串行（{@code synchronized}），慢客户端会阻塞生成线程。
 * 本机单用户场景够用；要面向多订阅者高并发，换成每订阅者一个有界队列 + 独立发送线程。</p>
 *
 * @author ChatSQL
 */
@Slf4j
@Service
public class SqlChatTaskStore {

    /** 任务已完成 */
    public static final String STATUS_DONE = "done";

    /** 任务失败 */
    public static final String STATUS_ERROR = "error";

    private static final String STATUS_RUNNING = "running";

    /** 已完成任务在内存里多留一会儿，避免紧接着的刷新还要走库 */
    private static final long RETAIN_SECONDS = 1800;

    private final SqlChatTaskMapper mapper;
    private final ObjectMapper json = new ObjectMapper();

    /** taskId -> 内存中的在跑/刚落库任务 */
    private final Map<String, ChatTask> live = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sqlchat-task-reaper");
        t.setDaemon(true);
        return t;
    });

    public SqlChatTaskStore(SqlChatTaskMapper mapper) {
        this.mapper = mapper;
    }

    // ==================== 任务生命周期 ====================

    /** 取内存中的任务；不存在返回 null（可能已落库但被驱逐） */
    public ChatTask get(String taskId) {
        return taskId == null ? null : live.get(taskId);
    }

    /** 新建任务：先登记内存再落一行 running，保证紧接着的续接一定命中内存 */
    public ChatTask create(String taskId, SqlChatStreamRequest req) {
        ChatTask task = new ChatTask(taskId, req);
        live.put(taskId, task);
        persist(task);
        return task;
    }

    /** 删除任务（内存 + 库）。「重新生成」先删再建，避免旧结果被重放出来。 */
    public boolean delete(String taskId) {
        ChatTask task = live.remove(taskId);
        if (task != null) {
            task.cancel();
        }
        int n = mapper.deleteById(taskId);
        return task != null || n > 0;
    }

    /** 显式取消（前端「停止」按钮）。注意：断开连接**不再**取消任务。 */
    public boolean cancel(String taskId) {
        ChatTask task = live.get(taskId);
        if (task == null) {
            return false;
        }
        task.cancel();
        return true;
    }

    /** 发布一个事件：追加到任务日志并广播给当前订阅者 */
    public void publish(ChatTask task, Map<String, Object> payload) {
        synchronized (task) {
            task.events.add(payload);
            if ("error".equals(payload.get("type"))) {
                task.status = STATUS_ERROR;
            }
            List<SseEmitter> dead = new ArrayList<>();
            for (SseEmitter emitter : task.subscribers) {
                if (!send(emitter, payload)) {
                    dead.add(emitter);
                }
            }
            for (SseEmitter emitter : dead) {
                detach(task, emitter);
            }
        }
    }

    /** 任务收尾：落库 + 关闭所有订阅连接 + 安排内存驱逐 */
    public void finish(ChatTask task) {
        List<SseEmitter> subscribers;
        synchronized (task) {
            if (task.finished) {
                return;
            }
            task.finished = true;
            if (STATUS_RUNNING.equals(task.status)) {
                task.status = STATUS_DONE;
            }
            subscribers = new ArrayList<>(task.subscribers);
            task.subscribers.clear();
        }
        // 任务已被 DELETE（「重新生成」会先删后建）时不能再落库：persist 走的是
        // 「库里没有就 insert」，否则会把刚删掉的行重新插回来——实测 probe_m2 就是这么复活的。
        if (live.get(task.taskId()) == task) {
            persist(task);
        } else {
            log.info("ChatSQL 任务已被删除，跳过收尾落库: taskId={}", task.taskId());
        }
        for (SseEmitter emitter : subscribers) {
            completeQuietly(emitter);
        }
        scheduler.schedule(() -> live.remove(task.taskId(), task), RETAIN_SECONDS, TimeUnit.SECONDS);
    }

    // ==================== 订阅 / 重放 ====================

    /**
     * 把一个新的 SSE 连接挂到任务上：先重放已产生的事件，再接收后续实时事件。
     *
     * <p>重放就是「从头再推一遍」，因此前端每次建连都必须先把卡片复位，否则 SQL 增量会叠加。</p>
     */
    public void attach(ChatTask task, SseEmitter emitter) {
        synchronized (task) {
            for (Map<String, Object> ev : task.events) {
                if (!send(emitter, ev)) {
                    return;
                }
            }
            if (task.finished) {
                completeQuietly(emitter);
                return;
            }
            task.subscribers.add(emitter);
        }
    }

    /**
     * 库里的历史任务重放（服务重启后 / 内存已驱逐）。
     *
     * @return true 表示库里确有该任务（事件已重放完毕，流已关闭）
     */
    public boolean replayPersisted(SseEmitter emitter, String taskId) {
        SqlChatTask row = mapper.selectById(taskId);
        if (row == null) {
            return false;
        }
        for (Map<String, Object> ev : parseEvents(row.getEvents())) {
            if (!send(emitter, ev)) {
                return true;
            }
        }
        // 库里还是 running，说明服务在这次生成中途重启过——生成流已随进程消失，无法续接
        if (!STATUS_DONE.equals(row.getStatus()) && !STATUS_ERROR.equals(row.getStatus())) {
            send(emitter, errorEvent("任务已中断（服务重启），请点「重试」"));
            row.setStatus(STATUS_ERROR);
            row.setUpdateTime(new Date());
            try {
                mapper.updateById(row);
            } catch (Exception e) {
                log.warn("ChatSQL 标记中断任务失败: taskId={}, err={}", taskId, e.getMessage());
            }
        }
        completeQuietly(emitter);
        return true;
    }

    /** 按会话列出任务（库），供前端重建整段对话 */
    public List<SqlChatTaskVO> listBySession(String sessionId) {
        LambdaQueryWrapper<SqlChatTask> q = Wrappers.<SqlChatTask>lambdaQuery()
                .eq(SqlChatTask::getSessionId, sessionId)
                .orderByAsc(SqlChatTask::getCreateTime);
        return mapper.selectList(q).stream().map(row -> {
            SqlChatTaskVO vo = new SqlChatTaskVO();
            vo.setTaskId(row.getTaskId());
            vo.setSessionId(row.getSessionId());
            vo.setDatasourceId(row.getDatasourceId());
            vo.setQuestion(row.getQuestion());
            vo.setTables(row.getTables());
            vo.setModel(row.getModel());
            vo.setStatus(row.getStatus());
            vo.setEvents(parseEvents(row.getEvents()));
            vo.setCreateTime(row.getCreateTime());
            return vo;
        }).toList();
    }

    // ==================== 内部工具 ====================

    /** 落库（内存里的最新事件 + 状态） */
    private void persist(ChatTask task) {
        try {
            SqlChatTask row = new SqlChatTask();
            row.setTaskId(task.taskId());
            row.setSessionId(task.sessionId);
            row.setDatasourceId(task.datasourceId);
            row.setQuestion(task.question);
            row.setTables(task.tables);
            row.setModel(task.model);
            synchronized (task) {
                row.setStatus(task.status);
                row.setEvents(json.writeValueAsString(task.events));
            }
            row.setUpdateTime(new Date());
            if (mapper.selectById(task.taskId()) == null) {
                row.setCreateTime(new Date());
                mapper.insert(row);
            } else {
                mapper.updateById(row);
            }
        } catch (Exception e) {
            // 落库失败不能影响本次生成：内存里的事件仍是完整的，只是丢了历史
            log.warn("ChatSQL 任务落库失败: taskId={}, err={}", task.taskId(), e.getMessage());
        }
    }

    private List<Map<String, Object>> parseEvents(String raw) {
        if (raw == null || raw.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return json.readValue(raw, new TypeReference<List<Map<String, Object>>>() {
            });
        } catch (Exception e) {
            log.warn("ChatSQL 任务事件解析失败: {}", e.getMessage());
            return new ArrayList<>();
        }
    }

    private static Map<String, Object> errorEvent(String message) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("type", "error");
        ev.put("message", message);
        return ev;
    }

    /** 写一帧事件；失败返回 false（表示该客户端已断开） */
    private boolean send(SseEmitter emitter, Map<String, Object> payload) {
        try {
            emitter.send(SseEmitter.event().data(payload, MediaType.APPLICATION_JSON));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void detach(ChatTask task, SseEmitter emitter) {
        task.subscribers.remove(emitter);
        completeQuietly(emitter);
    }

    private void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // 客户端已断开
        }
    }

    /**
     * 内存中的在跑任务。
     *
     * <p>{@code cancelled} 只在用户显式点「停止」时完成；网络断开不触发取消，
     * 这样关页面不会杀掉正在跑的生成。</p>
     */
    public static final class ChatTask {

        private final String taskId;
        private final String sessionId;
        private final Long datasourceId;
        private final String question;
        private final String tables;
        private final String model;

        /** 已产生的事件（顺序即 SSE 推送顺序） */
        private final List<Map<String, Object>> events = new ArrayList<>();

        /** 当前订阅者 */
        private final List<SseEmitter> subscribers = new ArrayList<>();

        private final Sinks.Empty<Void> cancelled = Sinks.empty();

        private volatile boolean cancelFlag = false;
        private String status = STATUS_RUNNING;
        private boolean finished = false;

        ChatTask(String taskId, SqlChatStreamRequest req) {
            this.taskId = taskId;
            this.sessionId = req.getSessionId();
            this.datasourceId = req.getDatasourceId();
            this.question = req.getQuestion();
            this.tables = req.getTables();
            this.model = req.getModel();
        }

        public String taskId() {
            return taskId;
        }

        public String status() {
            return status;
        }

        public boolean isCancelled() {
            return cancelFlag;
        }

        /** 显式取消：让 Reactor 立刻取消上游订阅，真正断开对模型的请求 */
        public void cancel() {
            cancelFlag = true;
            cancelled.tryEmitEmpty();
        }

        /** 取消信号，供 {@code takeUntilOther} 使用 */
        public Mono<Void> cancelSignal() {
            return cancelled.asMono();
        }
    }
}
