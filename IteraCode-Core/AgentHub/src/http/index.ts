import axios from "axios"
// 【修复 2026-11-24】BASE_URL 固化修复配套改动：从 ./config 追加导入 getBaseUrl，
// 供下方请求拦截器每次请求动态计算 baseURL（完整说明见拦截器处块注释）。
import { BASE_URL, HEADER, getBaseUrl } from "./config"
import { handleAuthError } from "@/api/authUtils"

const service = axios.create({
  baseURL: BASE_URL,
  withCredentials: false,
  headers: HEADER,
})

// 请求拦截器 - 自动携带 Token
service.interceptors.request.use(
  (config) => {
    /**
     * 【修复 2026-11-24】BASE_URL 固化导致登录/游客模式切换失效
     * 原代码：axios.create({ baseURL: BASE_URL, ... })，baseURL 在页面加载时定死；
     *         refreshBaseUrl() 只更新导出变量，实例不变。
     * 问题：双模式下（游客=本地 H2 / 登录=远程 MySQL），登录后仍走本地库、退出后仍走
     *       远程库，模式切换失效。
     * 业务背景：登录模式走 REMOTE_BASE_URL（MySQL 后端），免登录游客模式走
     *           LOCAL_BASE_URL（本地 H2），供内部客户不登录使用。
     * 修复：请求拦截器内每次请求动态 config.baseURL = getBaseUrl()，不改双模式设计，
     *       仅让切换真正生效；token 携带逻辑不变。
     * 更新时间：2026-11-24
     */
    config.baseURL = getBaseUrl()
    const token = localStorage.getItem("token")
    if (token !== null) {
      config.headers.Authorization = "Bearer " + token
    }
    return config
  },
  (error) => {
    console.log(error)
    return Promise.reject(error)
  }
)

// 响应拦截器 - 统一错误处理 + 401 拦截
service.interceptors.response.use(
  (res: any) => {
    return res.data
  },
  (error) => {
    if (error.response && error.response.status === 401) {
      handleAuthError()
    }
    console.log(error)
    return Promise.reject(error)
  }
)

export default service
