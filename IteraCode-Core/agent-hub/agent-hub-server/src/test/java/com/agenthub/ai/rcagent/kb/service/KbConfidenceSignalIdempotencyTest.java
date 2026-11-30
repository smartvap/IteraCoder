package com.agenthub.ai.rcagent.kb.service;

import com.agenthub.ai.rcagent.kb.constant.KbTargetObjectType;
import com.agenthub.ai.rcagent.kb.mapper.KbConfidenceSignalMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 置信度信号幂等：以幂等表唯一键为准，表不可用时降级进程内去重。
 */
class KbConfidenceSignalIdempotencyTest {

    private static final String DS = "ds-1";
    private static final long OBJ = 9L;
    private static final String KEY = "feedback#1:METRIC:9:confirm";

    private final KbConfidenceSignalMapper mapper = mock(KbConfidenceSignalMapper.class);
    private final KbConfidenceService service =
            new KbConfidenceService(null, null, null, null, null, mapper);

    @Test
    @DisplayName("唯一键冲突（影响行数 0）视为重复信号")
    void shouldTreatZeroAffectedRowsAsDuplicate() {
        when(mapper.insertIgnore(anyString(), anyString(), anyLong(), anyString()))
                .thenReturn(1, 0);
        assertFalse(service.isDuplicateSignal(DS, KbTargetObjectType.METRIC, OBJ, KEY));
        assertTrue(service.isDuplicateSignal(DS, KbTargetObjectType.METRIC, OBJ, KEY));
    }

    @Test
    @DisplayName("幂等表不可用时降级进程内去重，仍只生效一次")
    void shouldFallbackToInMemoryWhenTableMissing() {
        when(mapper.insertIgnore(anyString(), anyString(), anyLong(), anyString()))
                .thenThrow(new RuntimeException("Table 'ai_server.kb_confidence_signal' doesn't exist"));
        assertFalse(service.isDuplicateSignal(DS, KbTargetObjectType.METRIC, OBJ, KEY));
        assertTrue(service.isDuplicateSignal(DS, KbTargetObjectType.METRIC, OBJ, KEY));
        // 不同 signal_key 不受影响
        assertFalse(service.isDuplicateSignal(DS, KbTargetObjectType.METRIC, OBJ, KEY + "-2"));
    }
}
