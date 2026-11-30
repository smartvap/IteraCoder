package com.agenthub.ai.sqlchat.service;

import com.agenthub.ai.sqlchat.dto.SqlChatStreamRequest;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SqlChatTaskStore} 单元测试。
 *
 * <p>这层状态机决定了「刷新页面还能不能续上」，回归代价高、肉眼又看不出来，因此把几条关键不变量钉住：
 * 建行前先登记内存、error 事件决定任务状态、取消只对在跑任务生效且能真正打断上游。</p>
 *
 * <p>纯逻辑测试，不起 Spring 上下文。mapper 传 null：{@code persist} 内部吞掉落库异常，
 * 正好顺便验证「落库失败不影响内存状态」。</p>
 *
 * @author ChatSQL
 */
class SqlChatTaskStoreTest {

    private final SqlChatTaskStore store = new SqlChatTaskStore(null);

    private static SqlChatStreamRequest req(String taskId) {
        SqlChatStreamRequest req = new SqlChatStreamRequest();
        req.setTaskId(taskId);
        req.setDatasourceId(1L);
        req.setSessionId("s1");
        req.setQuestion("统计订单数");
        return req;
    }

    @Test
    void shouldRegisterInMemoryEvenWhenPersistFails() {
        SqlChatTaskStore.ChatTask task = store.create("t1", req("t1"));
        assertNotNull(task);
        // 关键顺序：先 live.put 再落库。反过来的话，落库失败的任务就再也续接不到了。
        assertEquals(task, store.get("t1"));
    }

    @Test
    void errorEventShouldDriveTaskStatus() {
        SqlChatTaskStore.ChatTask task = store.create("t2", req("t2"));
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("type", "step");
        store.publish(task, step);
        assertEquals("running", task.status());

        Map<String, Object> error = new LinkedHashMap<>();
        error.put("type", "error");
        error.put("message", "模型服务不可达");
        store.publish(task, error);
        assertEquals(SqlChatTaskStore.STATUS_ERROR, task.status());
    }

    @Test
    void finishShouldCoerceRunningToDone() {
        SqlChatTaskStore.ChatTask task = store.create("t3", req("t3"));
        store.finish(task);
        assertEquals(SqlChatTaskStore.STATUS_DONE, task.status());
        // 收尾是幂等的：重复调用不能把状态改回去
        store.finish(task);
        assertEquals(SqlChatTaskStore.STATUS_DONE, task.status());
    }

    @Test
    void cancelShouldOnlyHitRunningTaskAndBreakUpstream() throws Exception {
        SqlChatTaskStore.ChatTask task = store.create("t4", req("t4"));
        CompletableFuture<Void> upstream = task.cancelSignal().toFuture();
        assertFalse(upstream.isDone(), "未取消前 takeUntilOther 不应触发");

        assertTrue(store.cancel("t4"));
        assertTrue(task.isCancelled());
        // get 带超时：Sink 的完成是同步的，但不要在测试里假设线程模型
        upstream.get(1, TimeUnit.SECONDS);

        assertFalse(store.cancel("不存在"), "任务不在跑时取消应返回 false");
    }

    @Test
    void getShouldReturnNullForUnknownTask() {
        assertNull(store.get(null));
        assertNull(store.get("t_not_exist"));
    }
}
