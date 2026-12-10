package com.agenthub.ai.reverse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 【新增 2026-12-08】模型网络 API 配置（映射 server 模块的 tb_model_config 表，表名 model_config）。
 *
 * <p>为什么 reverse 模块自建实体：agent-hub-reverse 是被 agent-hub-server 依赖的独立模块，
 * 不能反向 import server 的 com.agenthub.ai.base.entity.ModelConfigEntity（见模块 pom 中
 * ApiResponse 自建先例的解耦说明）。本实体只映射逆向问答需要的列，其余列（user_id/ip_address/
 * temperature/max_tokens/create_time/update_time）不参与查询，selectList 按实体字段映射不受影响。</p>
 *
 * @author niezhuangzhuang
 * 更新时间 2026-12-08
 */
@TableName("model_config")
@Data
public class NetworkModelConfigEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 配置名（展示用） */
    private String configName;
    /** 模型类型：openai/network 为网络 API 类型 */
    private String modelType;
    /** 网络 API 侧模型名（OpenAI 兼容 /v1/chat/completions 的 model 参数） */
    private String modelName;
    /** 网络 API 基础地址（OpenAI 兼容，如 http://localhost:11434/v1） */
    private String baseUrl;
    /** 网络 API 密钥（本地 Ollama 等无需密钥时可为空） */
    private String apiKey;
    /** 是否启用：1=启用 */
    private Integer isActive;
}
