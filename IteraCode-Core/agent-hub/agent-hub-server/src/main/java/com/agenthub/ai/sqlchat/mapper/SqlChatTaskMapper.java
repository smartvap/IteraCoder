package com.agenthub.ai.sqlchat.mapper;

import com.agenthub.ai.sqlchat.entity.SqlChatTask;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * ChatSQL 问答任务 Mapper。
 *
 * <p>同 {@code SqlChatDatasourceMapper}：本包不在 {@code MyBatisPlusConfig} 的
 * {@code @MapperScan} 白名单内，必须显式标注 {@link Mapper}。</p>
 *
 * @author ChatSQL
 */
@Mapper
public interface SqlChatTaskMapper extends BaseMapper<SqlChatTask> {
}
