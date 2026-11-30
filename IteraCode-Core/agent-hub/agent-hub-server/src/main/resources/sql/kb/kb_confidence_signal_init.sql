-- ============================================================
-- 置信度信号幂等表 kb_confidence_signal 建表脚本（MySQL 8 / 库 ai_server）
-- 文件名：agent-hub-server/src/main/resources/sql/kb/kb_confidence_signal_init.sql
-- 用途：signal_key 幂等去重落库（原实现只在进程内 ConcurrentHashMap，重启/多实例会重复加减分）
-- 特点：CREATE TABLE IF NOT EXISTS 幂等，可重复执行
-- ============================================================

CREATE TABLE IF NOT EXISTS `kb_confidence_signal` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `ds_id`       VARCHAR(64)  NOT NULL COMMENT '数据源实例ID',
  `object_type` VARCHAR(32)  NOT NULL COMMENT '知识对象类型:SQL_TEMPLATE/COLUMN/RELATION/METRIC...',
  `object_id`   BIGINT       NOT NULL COMMENT '知识对象ID',
  `signal_key`  VARCHAR(128) NOT NULL COMMENT '信号幂等键(调用方提供)',
  `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次收到时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ds_object_signal` (`ds_id`, `object_type`, `object_id`, `signal_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='置信度信号幂等表';
