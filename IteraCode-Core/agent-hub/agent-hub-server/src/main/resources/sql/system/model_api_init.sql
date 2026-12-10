-- ============================================================
-- 系统设置 · 模型网络 API 配置表（MySQL 8 / utf8mb4）
-- 说明：
--   1. 单行配置（id 固定为 1），存模型网络 API 的请求地址 / API Key / 启用状态 / 备注；
--   2. 可由 DBA 手工执行到 ai_server 库；全部使用 IF NOT EXISTS / 幂等插入，可重复执行；
--   3. api_key 明文入库（与库内其他凭据口径一致），接口层回显脱敏（只回是否已配置 + 末 4 位）、不写日志；
--      保存时前端重输才覆盖，留空表示保留原 Key。
-- @author niezhuangzhuang
-- 更新时间: 2026-12-08
-- ============================================================

CREATE TABLE IF NOT EXISTS `tb_system_setting` (
  `id`          BIGINT        NOT NULL COMMENT '固定为 1（单行配置）',
  `base_url`    VARCHAR(512)  DEFAULT NULL COMMENT '模型 API 请求地址，如 https://api.deepseek.com 或 http://localhost:11434',
  `api_key`     VARCHAR(512)  DEFAULT NULL COMMENT 'API Key（接口回显脱敏，不写日志）',
  `enabled`     TINYINT       NOT NULL DEFAULT 1 COMMENT '是否启用：1 启用 0 停用',
  `remark`      VARCHAR(512)  DEFAULT NULL COMMENT '备注',
  `updated_by`  BIGINT        DEFAULT NULL COMMENT '最后修改人',
  `update_time` DATETIME      DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统设置-模型网络 API 配置（单行）';

-- 幂等初始化单行配置（仅当不存在时插入）
INSERT INTO `tb_system_setting` (`id`, `enabled`)
SELECT 1, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `tb_system_setting` WHERE `id` = 1);
