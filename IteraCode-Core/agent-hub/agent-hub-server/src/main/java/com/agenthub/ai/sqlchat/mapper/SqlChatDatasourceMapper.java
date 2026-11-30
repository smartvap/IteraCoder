package com.agenthub.ai.sqlchat.mapper;

import com.agenthub.ai.sqlchat.entity.SqlChatDatasource;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * ChatSQL 数据源 Mapper。
 *
 * <p>注意：{@code base.config.MyBatisPlusConfig} 的 {@code @MapperScan} 只覆盖
 * {@code com.agenthub.ai.base.mapper} 与 {@code com.agenthub.ai.workflow.mapper}，
 * 本包不在白名单内，因此**必须**显式标注 {@link Mapper}，否则注入失败。</p>
 *
 * @author ChatSQL
 */
@Mapper
public interface SqlChatDatasourceMapper extends BaseMapper<SqlChatDatasource> {
}
