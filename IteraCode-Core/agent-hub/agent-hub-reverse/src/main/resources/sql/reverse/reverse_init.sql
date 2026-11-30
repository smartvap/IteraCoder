-- ============================================================
-- 逆向工程 Agent · 表结构（MySQL 8 / utf8mb4）
-- 说明：
--   1. 服务启动时 ReverseDatabaseInitializer 会读取本文件自动建表（仅 MySQL）；
--   2. 也可由 DBA 手工执行；
--   3. 全部使用 IF NOT EXISTS，可重复执行。
-- ============================================================

CREATE TABLE IF NOT EXISTS `tb_reverse_job` (
  `id`            BIGINT        NOT NULL AUTO_INCREMENT,
  `job_no`        VARCHAR(32)   NOT NULL COMMENT '作业号 RVyyyyMMddHHmmssNNN',
  `name`          VARCHAR(128)  NOT NULL COMMENT '作业名',
  `source_type`   VARCHAR(16)   NOT NULL COMMENT 'TAR/ZIP/DIR',
  `source_path`   VARCHAR(512)  NOT NULL COMMENT '部署包路径（白名单内）',
  `source_packages` TEXT        NULL COMMENT '选中包文件列表 JSON，NULL=整目录',
  `llm_analyze`   TINYINT      DEFAULT 0 COMMENT '入库后是否执行 LLM 模块编排分析',
  `status`        VARCHAR(16)   NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/DONE/FAILED/CANCELED',
  `stage`         VARCHAR(24)   DEFAULT NULL COMMENT '当前阶段',
  `progress`      INT           NOT NULL DEFAULT 0 COMMENT '0-100',
  `package_count` INT           DEFAULT 0,
  `unit_count`    INT           DEFAULT 0,
  `class_count`   INT           DEFAULT 0,
  `method_count`  INT           DEFAULT 0,
  `edge_count`    INT           DEFAULT 0,
  `container_id`  VARCHAR(64)   DEFAULT NULL COMMENT '运行中容器 id（取消/孤儿清理用）',
  `work_dir`      VARCHAR(512)  DEFAULT NULL COMMENT '作业工作目录',
  `error_msg`     VARCHAR(2000) DEFAULT NULL,
  `created_by`    BIGINT        DEFAULT NULL,
  `created_at`    DATETIME      DEFAULT CURRENT_TIMESTAMP,
  `started_at`    DATETIME      DEFAULT NULL,
  `finished_at`   DATETIME      DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_job_no` (`job_no`),
  KEY `idx_status_created` (`status`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='逆向作业';

CREATE TABLE IF NOT EXISTS `tb_reverse_unit` (
  `id`         BIGINT       NOT NULL AUTO_INCREMENT,
  `job_id`     BIGINT       NOT NULL,
  `unit_name`  VARCHAR(256) DEFAULT NULL COMMENT 'jar 名或 classes 目录名',
  `sha256`     CHAR(64)     DEFAULT NULL COMMENT '去重依据',
  `java_files` INT          DEFAULT 0,
  `seconds`    DECIMAL(10,1) DEFAULT NULL COMMENT '反编译耗时（秒）',
  `status`     VARCHAR(16)  DEFAULT NULL COMMENT 'DONE/FAILED',
  PRIMARY KEY (`id`),
  KEY `idx_job` (`job_id`),
  KEY `idx_sha` (`job_id`, `sha256`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='反编译单元';

CREATE TABLE IF NOT EXISTS `tb_reverse_receipt` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `job_id`      BIGINT       NOT NULL,
  `stage`       VARCHAR(24)  NOT NULL,
  `status`      VARCHAR(8)   NOT NULL COMMENT 'PASS/WARN/FAIL',
  `checks`      INT          DEFAULT 0,
  `errors`      INT          DEFAULT 0,
  `warnings`    INT          DEFAULT 0,
  `seconds`     DECIMAL(10,1) DEFAULT NULL,
  `detail_json` JSON         DEFAULT NULL COMMENT '检查项明细/证据计数/失败清单',
  `created_at`  DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_job_stage` (`job_id`, `stage`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='阶段回执';

CREATE TABLE IF NOT EXISTS `tb_reverse_artifact` (
  `id`      BIGINT      NOT NULL AUTO_INCREMENT,
  `job_id`  BIGINT      NOT NULL,
  `kind`    VARCHAR(32) NOT NULL COMMENT 'HTML_ARCHIFY/HTML_TREE/HTML_STANDALONE/JSON_VIEW/JSON_INDEX/RECEIPT/PREVIEW_PNG',
  `path`    VARCHAR(512) DEFAULT NULL COMMENT '本地绝对路径或 OSS key',
  `storage` VARCHAR(16)  DEFAULT 'LOCAL' COMMENT 'LOCAL/OSS',
  `sha256`  CHAR(64)     DEFAULT NULL,
  `bytes`   BIGINT       DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_job_kind` (`job_id`, `kind`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='产物登记';

CREATE TABLE IF NOT EXISTS `tb_reverse_class` (
  `id`           BIGINT       NOT NULL AUTO_INCREMENT,
  `job_id`       BIGINT       NOT NULL,
  `fqn`          VARCHAR(512) NOT NULL COMMENT '全限定名',
  `name`         VARCHAR(128) DEFAULT NULL COMMENT '简单类名',
  `pkg`          VARCHAR(384) DEFAULT NULL COMMENT '包名',
  `module`       VARCHAR(128) DEFAULT NULL COMMENT '所属部署包/模块',
  `module_name`  VARCHAR(512) DEFAULT NULL COMMENT 'LLM 编排分析回填的模块名（=module，供 join）',
  `kind`         VARCHAR(16)  DEFAULT NULL COMMENT 'class/interface/enum/annotation',
  `extends_cls`  VARCHAR(256) DEFAULT NULL COMMENT '父类简单名',
  `file_path`    VARCHAR(512) DEFAULT NULL COMMENT '源码相对路径（证据定位）',
  `start_line`   INT          DEFAULT NULL,
  `end_line`     INT          DEFAULT NULL,
  `method_count` INT          DEFAULT 0,
  `business`     TINYINT      DEFAULT 1 COMMENT '1 业务类 / 0 依赖库类',
  PRIMARY KEY (`id`),
  KEY `idx_job_fqn` (`job_id`, `fqn`(191)),
  KEY `idx_job_name` (`job_id`, `name`),
  KEY `idx_job_module` (`job_id`, `module`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='类索引';

CREATE TABLE IF NOT EXISTS `tb_reverse_class_edge` (
  `id`       BIGINT       NOT NULL AUTO_INCREMENT,
  `job_id`   BIGINT       NOT NULL,
  `from_fqn` VARCHAR(512) NOT NULL,
  `to_fqn`   VARCHAR(512) NOT NULL,
  `weight`   INT          DEFAULT 1 COMMENT '引用次数',
  PRIMARY KEY (`id`),
  KEY `idx_job_from` (`job_id`, `from_fqn`(191)),
  KEY `idx_job_to` (`job_id`, `to_fqn`(191))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='类依赖边';

CREATE TABLE IF NOT EXISTS `tb_reverse_tool_call` (
  `id`          BIGINT      NOT NULL AUTO_INCREMENT,
  `job_id`      BIGINT      DEFAULT NULL,
  `tool_name`   VARCHAR(64) DEFAULT NULL,
  `args_json`   JSON        DEFAULT NULL,
  `result_rows` INT         DEFAULT 0 COMMENT '0 表示空结果',
  `elapsed_ms`  INT         DEFAULT 0,
  `user_id`     BIGINT      DEFAULT NULL,
  `created_at`  DATETIME    DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_job_created` (`job_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Agent 工具调用审计';

-- 【新增 2026-11-30】LLM 模块编排分析结果（ReverseAnalysisService 写入，
-- Agent 工具 reverse_module_analysis 查询）
CREATE TABLE IF NOT EXISTS `tb_reverse_module` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `job_id`      BIGINT       NOT NULL,
  `module_name` VARCHAR(256) NOT NULL COMMENT '模块名（=类索引 module）',
  `description` TEXT         DEFAULT NULL COMMENT '模块职责一句话描述（LLM 生成）',
  `key_classes` TEXT         DEFAULT NULL COMMENT '关键类 fqn 列表（JSON 数组）',
  `created_at`  DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_job_module` (`job_id`, `module_name`(191))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='LLM 模块编排分析';
