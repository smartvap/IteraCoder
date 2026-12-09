# 逆向工程提升为一级菜单目录 — 改动报告

日期：2026-11-24 ｜ 改动文件：仅 `src/router/config.ts`（BasicAside.vue 未动，其逻辑已支持二级菜单）

## 一、问题

逆向工程入口原埋在「历史记录」二级菜单下（4 条路由平铺挂在 `/history` 的 children），用户要求提为一级菜单目录。

## 二、改动前后菜单结构对比

改动前（BasicAside 渲染）：

```
- 对话
- 数据问答
  - 归因分析智能体 / 数据源与智能体 / 知识库维护
- 历史记录
  - 对话历史 / 工作流查询 / 逆向工程 / Token统计
- 系统管理 ...
```

改动后：

```
- 对话
- 数据问答
  - 归因分析智能体 / 数据源与智能体 / 知识库维护
- 逆向工程            ← 新一级目录（icon: Search）
  - 逆向作业（/reverse/jobs）
  - 逆向问答（/reverse/chat）
- 历史记录
  - 对话历史 / 工作流查询 / Token统计   ← 逆向已移出
- 系统管理 ...
```

详情页（reverseJobDetail）与结构图（reverseJobGraph）保持 `isMenu:false`，不入菜单。

## 三、路由表（改动后）

| path | name | meta.isMenu | 说明 |
|---|---|---|---|
| `/reverse` | `reverse` | true | 父级目录，redirect → `/reverse/jobs`（兑住旧地址 `/reverse`） |
| `/reverse/jobs` | `reverseJobs` | true | 列表页（原 path `/reverse`，为避免父子同路径冲突改为 `/reverse/jobs`） |
| `/reverse/chat` | `reverseChat` | true | 问答页（原 isMenu:false，现入菜单） |
| `/reverse/jobs/:id` | `reverseJobDetail` | false | 作业详情 |
| `/reverse/jobs/:id/graph` | `reverseJobGraph` | false | 结构图 |

- 参照 `/data-qa` 模式：父 redirect 到第一个子页 + children 绝对路径子路由。
- 4 个页面 name 全部保持不变（`reverseJobs`/`reverseJobDetail`/`reverseJobGraph`/`reverseChat`），页面间跳转全部用 name，零改动。
- `/history` children 仅剩：对话历史、工作流查询、Token统计。
- 修改处已按规范留块注释（原代码原文、问题、更新时间 2026-11-24；新块注明参照 /data-qa 模式）。

## 四、验证结果（真实执行）

- 命令：`npm run build`（workdir `D:\work\IteraCoder\IteraCode-Core\AgentHub`，含 `vue-tsc` 类型检查）
- 结果：**EXIT=0**，`✓ built in 11.74s`，2572 modules transformed。
- 输出中仅存在原有警告（@vueuse PURE 注释、chunk >500kB 体积提示），与本次改动无关。
- dev 服务（8088）若在跑，vite 热更新已自动生效；**用户需刷新浏览器页面**以看到新菜单。

## 五、风险 / 假设

- 旧地址 `/reverse` 由父级 redirect 兜底可访问；若有外部书签指向 `/reverse` 不受影响。
- BasicAside.vue 按 `meta.isMenu` 过滤并渲染 el-sub-menu，一级目录含 isMenu 子项即自动成为二级菜单，无需改动（已确认未改动该文件）。
