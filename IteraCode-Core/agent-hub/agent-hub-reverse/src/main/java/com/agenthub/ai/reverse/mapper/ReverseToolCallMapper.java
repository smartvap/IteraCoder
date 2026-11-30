package com.agenthub.ai.reverse.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.agenthub.ai.reverse.entity.ReverseToolCall;
import org.apache.ibatis.annotations.Mapper;

/**
 * Agent 工具调用审计数据访问。
 * @author niezhuangzhuang
 * 迁移说明：自 agent-hub-server com.agenthub.ai.reverse 迁移至 agent-hub-reverse 独立模块；更新时间 2026-11-24
 */
@Mapper
public interface ReverseToolCallMapper extends BaseMapper<ReverseToolCall> {
}
