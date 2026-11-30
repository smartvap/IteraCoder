import type { RouteRecordRaw } from "vue-router"

const routes: RouteRecordRaw[] = [
  {
    path: "/",
    name: "index",
    redirect: "/login",
    meta: {
      isMenu: false,
      requiresAuth: false,
    },
  },
  {
    path: "/login",
    name: "login",
    component: () => import("@/view/login/LoginView.vue"),
    meta: {
      isMenu: true,
      requiresAuth: false,
      description: "智能维护平台",
      icon: "Avatar",
    },
  },
  // {
  //   path: "/ragChat",
  //   name: "ragChat",
  //   component: () => import("@/view/ragChat/RagChatView.vue"),
  //   meta: {
  //     isMenu: true,
  //     description: "AI问答",
  //     icon: "ChatDotRound",
  //     requiresAuth: true,
  //   },
  // },
  {
    path: "/agent-chat",
    name: "agentChat",
    component: () => import("@/view/chat/AgentChat.vue"),
    meta: {
      isMenu: true,
      title: "对话",
      description: "对话",
      icon: "ChatDotRound",
      requiresAuth: true,
    },
  },
  {
    path: "/data-qa",
    name: "dataQa",
    redirect: "/sql-chat",
    meta: {
      isMenu: true,
      title: "数据问答",
      description: "数据问答",
      icon: "Coin",
      requiresAuth: true,
    },
    children: [
      {
        path: "/sql-chat",
        name: "sqlChat",
        component: () => import("@/view/sqlChat/SqlChatView.vue"),
        meta: {
          isMenu: true,
          title: "归因分析智能体",
          description: "归因分析智能体",
          icon: "ChatLineSquare",
          requiresAuth: true,
        },
      },
      {
        path: "/data-qa/datasource",
        name: "dataQaDatasource",
        component: () => import("@/view/dataQa/DatasourceAgentView.vue"),
        meta: {
          isMenu: true,
          title: "数据源与智能体",
          description: "数据源与智能体",
          icon: "Connection",
          requiresAuth: true,
        },
      },
      {
        path: "/data-qa/knowledge",
        name: "dataQaKnowledge",
        component: () => import("@/view/dataQa/KnowledgeBaseView.vue"),
        meta: {
          isMenu: true,
          title: "知识库维护",
          description: "知识库维护",
          icon: "Collection",
          requiresAuth: true,
        },
      },
    ],
  },
  // ===== 逆向工程（一级菜单目录，参照 /data-qa 模式：父 redirect 到第一个子页 + children 绝对路径子路由）=====
  // [2026-11-24] 从 /history children 移出提升为一级目录；列表页路径 /reverse 改为 /reverse/jobs（避免父子同路径冲突），父级 redirect 兑住旧地址；name 全部保持不变，页面内跳转零改动。
  {
    path: "/reverse",
    name: "reverse",
    redirect: "/reverse/jobs",
    meta: {
      isMenu: true,
      title: "逆向工程",
      description: "逆向工程",
      icon: "Search",
      requiresAuth: true,
    },
    children: [
      {
        path: "/reverse/jobs",
        name: "reverseJobs",
        component: () => import("@/view/reverse/ReverseJobListView.vue"),
        meta: {
          isMenu: true,
          title: "逆向作业",
          description: "逆向作业",
          icon: "Search",
          requiresAuth: true,
        },
      },
      {
        path: "/reverse/chat",
        name: "reverseChat",
        component: () => import("@/view/reverse/ReverseChatView.vue"),
        meta: {
          isMenu: true,
          title: "逆向问答",
          description: "逆向问答",
          icon: "ChatDotRound",
          requiresAuth: true,
        },
      },
      {
        path: "/reverse/jobs/:id",
        name: "reverseJobDetail",
        component: () => import("@/view/reverse/ReverseJobDetailView.vue"),
        meta: {
          isMenu: false,
          title: "作业详情",
          description: "逆向作业详情",
          requiresAuth: true,
        },
      },
      {
        path: "/reverse/jobs/:id/graph",
        name: "reverseJobGraph",
        component: () => import("@/view/reverse/ReverseGraphView.vue"),
        meta: {
          isMenu: false,
          title: "结构图",
          description: "逆向结构图",
          requiresAuth: true,
        },
      },
    ],
  },
  {
    path: "/history",
    name: "history",
    redirect: "/conversation-history",
    meta: {
      isMenu: true,
      title: "历史记录",
      description: "历史记录",
      icon: "Clock",
      requiresAuth: true,
    },
    children: [
      {
        path: "/conversation-history",
        name: "conversationHistory",
        component: () => import("@/view/history/ConversationHistoryView.vue"),
        meta: {
          isMenu: true,
          description: "对话历史",
          icon: "ChatLineSquare",
          requiresAuth: true,
        },
      },
      {
        path: "/workflow-list",
        name: "workflowList",
        component: () => import("@/view/workflow/WorkflowListView.vue"),
        meta: {
          isMenu: true,
          description: "工作流查询",
          icon: "Cpu",
          requiresAuth: true,
        },
      },
      /*
       * [2026-11-24 变更] 逆向工程 4 条路由已从 /history children 移出，提升为一级菜单目录 /reverse（见上方独立路由块）。
       * 问题：逆向入口原埋在「历史记录」二级菜单下，用户要求提为一级目录。
       * 原代码原文：
       *   { path: "/reverse", name: "reverseJobs", component: ReverseJobListView, meta: { isMenu: true, description: "逆向工程", icon: "Search", requiresAuth: true } },
       *   { path: "/reverse/jobs/:id", name: "reverseJobDetail", component: ReverseJobDetailView, meta: { isMenu: false, title: "作业详情", description: "逆向作业详情", requiresAuth: true } },
       *   { path: "/reverse/jobs/:id/graph", name: "reverseJobGraph", component: ReverseGraphView, meta: { isMenu: false, title: "结构图", description: "逆向结构图", requiresAuth: true } },
       *   { path: "/reverse/chat", name: "reverseChat", component: ReverseChatView, meta: { isMenu: false, title: "逆向问答", description: "逆向结构问答", requiresAuth: true } },
       */
      {
        path: "/stats-token",
        name: "tokenStats",
        component: () => import("@/view/stats/TokenStatsView.vue"),
        meta: {
          isMenu: true,
          description: "Token统计",
          icon: "DataAnalysis",
          requiresAuth: true,
        },
      },
    ],
  },
  {
    path: "/system",
    name: "system",
    redirect: "/sensitive-word",
    meta: {
      isMenu: true,
      title: "系统管理",
      description: "系统管理",
      icon: "Setting",
      requiresAuth: true,
    },
    children: [
      {
        path: "/sensitive-word",
        name: "sensitiveWord",
        component: () => import("@/view/sensitive/SensitiveWordView.vue"),
        meta: {
          isMenu: true,
          description: "敏感词管理",
          icon: "WarningFilled",
          requiresAuth: true,
        },
      },
      {
        path: "/settings",
        name: "settings",
        component: () => import("@/view/settings/SettingsView.vue"),
        meta: {
          isMenu: true,
          description: "系统设置",
          icon: "Tools",
          requiresAuth: true,
        },
      },
    ],
  },
  {
    path: "/personal",
    name: "personal",
    redirect: "/profile",
    meta: {
      isMenu: true,
      title: "个人中心",
      description: "个人中心",
      icon: "User",
      requiresAuth: true,
    },
    children: [
      {
        path: "/profile",
        name: "profile",
        component: () => import("@/view/profile/ProfileView.vue"),
        meta: {
          isMenu: true,
          description: "个人资料",
          icon: "User",
          requiresAuth: true,
        },
      },
    ],
  },
  {
    path: "/stats",
    name: "Stats",
    component: () => import("@/view/stats/StatsView.vue"),
    meta: { title: "Token 统计" },
  },
  // {
  //   path: "/user",
  //   name: "user",
  //   component: () => import("@/view/user/UserView.vue"),
  //   meta: {
  //     isMenu: true,
  //     description: "用户管理",
  //     icon: "UserFilled",
  //     requiresAuth: true,
  //   },
  // },
  // {
  //   path: "/logInfo",
  //   name: "logInfo",
  //   component: () => import("@/view/logInfo/LogInfoView.vue"),
  //   meta: {
  //     isMenu: true,
  //     description: "日志管理",
  //     icon: "List",
  //     requiresAuth: true,
  //   },
  // },
]

export default routes
