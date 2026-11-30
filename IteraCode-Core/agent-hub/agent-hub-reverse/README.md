# agent-hub-reverse 逆向工程独立模块

## 模块边界

本模块承载逆向工程（部署包反编译 / 索引 / 依赖图 / 结构化校验 / 出图）的持久化与配置层：

- `com.agenthub.ai.reverse.constant`：阶段 / 状态 / 产物类型枚举
- `com.agenthub.ai.reverse.config`：模块配置（`agenthub.reverse` 前缀）与建表器
- `com.agenthub.ai.reverse.entity`：MyBatis-Plus 实体（`tb_reverse_*` 表）
- `com.agenthub.ai.reverse.mapper`：MyBatis-Plus Mapper（`@MapperScan` 包名不变）
- `com.agenthub.ai.reverse.common`：模块内通用响应类 `ApiResponse`
- `resources/sql/reverse/reverse_init.sql`：DDL 单一来源（classpath 加载）

业务编排（作业调度、容器沙箱执行、Agent 问答）仍留在 agent-hub-server，后续可继续下沉至本模块。

## 依赖关系

- 父工程：`com.agenthub:agent-hub`（版本与依赖统一管理，GAV 对齐先例模块 agent-hub-dbaccess）
- 本模块依赖（版本全部来自父 pom dependencyManagement，不写死）：
  - `spring-boot-starter-web`（含 spring-boot-starter，提供 `@ConfigurationProperties` / `@Component` / `ApplicationRunner` 能力）
  - `mybatis-plus-spring-boot3-starter`（实体注解 + BaseMapper）
  - `spring-ai-starter-model-ollama`（对齐 server 的 spring-ai 依赖写法）
  - `lombok`（仅编译期，optional）
- `agent-hub-server` 依赖本模块（同 dbaccess 先例，`${project.version}` 直引，父 pom dependencyManagement 无需登记）
- 本模块不依赖 server：`BaseResponse` 位于 server（`com.agenthub.ai.base.common`），为避免反向依赖，本模块自建同构的 `com.agenthub.ai.reverse.common.ApiResponse`（code/data/msg），实现解耦

## 迁移清单（2026-11-24，自 agent-hub-server 迁入，包名不变）

| 包 | 类 |
| --- | --- |
| constant（3） | ArtifactKind、ReverseStage、ReverseStatus |
| config（2） | ReverseProperties、ReverseDatabaseInitializer |
| entity（7） | ReverseArtifact、ReverseClassEdge、ReverseClassInfo、ReverseJob、ReverseReceipt、ReverseToolCall、ReverseUnit |
| mapper（7） | ReverseArtifactMapper、ReverseClassEdgeMapper、ReverseClassMapper、ReverseJobMapper、ReverseReceiptMapper、ReverseToolCallMapper、ReverseUnitMapper |
| resources | sql/reverse/reverse_init.sql |
| 新增 | common/ApiResponse（结构与 server BaseResponse 一致） |

## 运行时说明

- 包名 `com.agenthub.ai.reverse` 保持不变：server 的 `@MapperScan`（MyBatisPlusConfig，已含 `com.agenthub.ai.reverse.mapper`）与组件扫描无需修改
- `reverse_init.sql` 由 `ReverseDatabaseInitializer` 通过 `classpath:sql/reverse/reverse_init.sql` 加载；迁移后该文件随本模块 jar 进入运行时 classpath，加载路径不变
- server 内旧 `com/agenthub/ai/reverse/` 目录与 `resources/sql/reverse/` 已删除，避免类重复
