<template>
  <div class="profile-container">
    <el-card class="profile-card">
      <template #header>
        <div class="profile-header">
          <el-avatar :size="48" class="profile-avatar">{{ avatarText }}</el-avatar>
          <div class="profile-title">
            <span class="name">{{ userInfo.name || userInfo.userName || appStore.username }}</span>
            <span class="sub">个人中心</span>
          </div>
        </div>
      </template>

      <el-tabs v-model="activeTab">
        <!-- 基本信息 -->
        <el-tab-pane label="基本信息" name="info">
          <el-descriptions :column="1" border class="info-desc">
            <el-descriptions-item label="用户名">{{ userInfo.userName }}</el-descriptions-item>
            <el-descriptions-item label="姓名">{{ userInfo.name || "-" }}</el-descriptions-item>
            <el-descriptions-item label="手机号">{{ userInfo.phone || "-" }}</el-descriptions-item>
            <el-descriptions-item label="性别">{{ userInfo.sex || "-" }}</el-descriptions-item>
            <el-descriptions-item label="身份证号">{{ userInfo.idNumber || "-" }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              <el-tag :type="userInfo.status === 1 ? 'success' : 'danger'">
                {{ userInfo.status === 1 ? "启用" : "禁用" }}
              </el-tag>
            </el-descriptions-item>
          </el-descriptions>
        </el-tab-pane>

        <!-- 修改密码 -->
        <el-tab-pane label="修改密码" name="password">
          <el-form
            ref="pwdFormRef"
            :model="pwdForm"
            :rules="pwdRules"
            label-width="100px"
            class="pwd-form"
            v-loading="pwdLoading"
          >
            <el-form-item label="旧密码" prop="oldPassword">
              <el-input
                v-model="pwdForm.oldPassword"
                type="password"
                placeholder="请输入旧密码"
                show-password
              />
            </el-form-item>
            <el-form-item label="新密码" prop="newPassword">
              <el-input
                v-model="pwdForm.newPassword"
                type="password"
                placeholder="请输入新密码"
                show-password
              />
            </el-form-item>
            <el-form-item label="确认密码" prop="confirmPassword">
              <el-input
                v-model="pwdForm.confirmPassword"
                type="password"
                placeholder="请再次输入新密码"
                show-password
              />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="pwdLoading" @click="handleChangePassword">
                确认修改
              </el-button>
            </el-form-item>
          </el-form>
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ElMessage } from "element-plus"
import { useAppStore } from "@/store/app"
import { updatePasswordApi } from "@/api/UserApi"
import type { FormInstance, FormRules } from "element-plus"

const appStore = useAppStore()
const route = useRoute()
const router = useRouter()

const activeTab = ref("info")

interface UserInfo {
  id: number
  name?: string
  userName: string
  phone?: string
  sex?: string
  idNumber?: string
  status?: number
}

const userInfo = ref<UserInfo>({
  id: Number(localStorage.getItem("userId")) || 0,
  userName: appStore.username || localStorage.getItem("username") || "",
})

const avatarText = computed(() => {
  const name = userInfo.value.name || userInfo.value.userName || "用"
  return name.charAt(0).toUpperCase()
})

// 修改密码
const pwdFormRef = ref<FormInstance>()
const pwdLoading = ref(false)
const pwdForm = reactive({
  oldPassword: "",
  newPassword: "",
  confirmPassword: "",
})

const pwdRules: FormRules = {
  oldPassword: [{ required: true, message: "请输入旧密码", trigger: "blur" }],
  newPassword: [
    { required: true, message: "请输入新密码", trigger: "blur" },
    { min: 6, message: "密码长度不能少于 6 位", trigger: "blur" },
  ],
  confirmPassword: [
    { required: true, message: "请再次输入新密码", trigger: "blur" },
    {
      validator: (_rule, value, callback) => {
        if (value !== pwdForm.newPassword) {
          callback(new Error("两次输入的密码不一致"))
        } else {
          callback()
        }
      },
      trigger: "blur",
    },
  ],
}

// 加载当前用户信息
async function loadUserInfo() {
  const id = userInfo.value.id
  if (!id) return
  try {
    const res = await fetch(`/api/v1/user/${id}`, { method: "GET" })
    const data = await res.json()
    if (data.code === 0 && data.data) {
      userInfo.value = { ...userInfo.value, ...data.data }
    }
  } catch (_e) {
    // 加载失败时保留本地信息，不阻塞页面
  }
}

async function handleChangePassword() {
  if (!pwdFormRef.value) return
  const valid = await pwdFormRef.value.validate().catch(() => false)
  if (!valid) return

  pwdLoading.value = true
  try {
    const res: any = await updatePasswordApi({
      id: userInfo.value.id,
      oldPassword: pwdForm.oldPassword,
      newPassword: pwdForm.newPassword,
      confirmPassword: pwdForm.confirmPassword,
    })
    if (res.code === 0) {
      ElMessage.success("密码修改成功，请重新登录")
      pwdFormRef.value.resetFields()
      // 修改成功后退出登录，跳转登录页
      appStore.logout()
      setTimeout(() => {
        router.push({ name: "login" })
      }, 500)
    } else {
      ElMessage.error(res.message || "修改密码失败")
    }
  } catch (e: any) {
    ElMessage.error(e?.message || "修改密码失败，请稍后重试")
  } finally {
    pwdLoading.value = false
  }
}

onMounted(() => {
  if (route.query.tab === "password") {
    activeTab.value = "password"
  }
  loadUserInfo()
})
</script>

<style scoped lang="less">
.profile-container {
  display: flex;
  justify-content: center;
  padding: 20px;

  .profile-card {
    width: 560px;
    max-width: 100%;
  }

  .profile-header {
    display: flex;
    align-items: center;
    gap: 14px;

    .profile-avatar {
      background: #409eff;
      color: #fff;
      font-size: 20px;
      font-weight: 600;
    }

    .profile-title {
      display: flex;
      flex-direction: column;

      .name {
        font-size: 18px;
        font-weight: 600;
        color: #303133;
      }
      .sub {
        font-size: 12px;
        color: #909399;
      }
    }
  }

  .info-desc {
    margin-top: 8px;
  }

  .pwd-form {
    max-width: 420px;
    margin-top: 8px;
  }
}
</style>
