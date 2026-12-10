package com.agenthub.ai.reverse.mapper;

import com.agenthub.ai.reverse.entity.NetworkModelConfigEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 【新增 2026-12-08】模型网络 API 配置数据访问（tb_model_config 表，server 模块的
 * ModelConfigMapper 管理其 CRUD；本接口只供逆向问答读取启用配置）。
 *
 * <p>命名说明：不能与 server 模块 com.agenthub.ai.base.mapper.ModelConfigMapper 同简单名，
 * 否则两个 @Mapper 接口扫描出的 Bean 名都为 modelConfigMapper，Spring 启动即冲突。
 * 故命名为 NetworkModelConfigMapper（Bean 名 networkModelConfigMapper）。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-12-08
 */
@Mapper
public interface NetworkModelConfigMapper extends BaseMapper<NetworkModelConfigEntity> {
}
