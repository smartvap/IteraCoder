package com.agenthub.ai.reverse.mapper;

import com.agenthub.ai.reverse.entity.ReverseModule;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * LLM 模块编排分析结果数据访问。
 *
 * @author niezhuangzhuang
 * 更新时间 2026-11-30
 */
@Mapper
public interface ReverseModuleMapper extends BaseMapper<ReverseModule> {
}
