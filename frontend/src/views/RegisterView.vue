<template>
  <div class="auth-page">
    <div class="auth-card panel">
      <h1 class="auth-title">注册新账号</h1>
      <p class="page-subtitle">注册即获赠 10,000.00 测试币体验金，并自动生成链上托管钱包</p>

      <el-alert
        v-if="errorInfo"
        type="error"
        :closable="false"
        show-icon
        class="auth-alert"
        :title="errorInfo.status ? `注册失败（HTTP ${errorInfo.status}）` : '注册失败'"
      >
        <div class="error-detail">{{ errorInfo.message }}</div>
        <div v-if="errorInfo.code" class="error-meta">错误码：{{ errorInfo.code }}</div>
      </el-alert>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="submit">
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" placeholder="3–20 位字母、数字或下划线" autocomplete="username" />
          <div class="form-tip">用户名须为 3–20 位字母、数字或下划线</div>
        </el-form-item>
        <el-form-item label="昵称" prop="nickname">
          <el-input v-model="form.nickname" placeholder="展示名称，最长 30 个字符" maxlength="30" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="6–64 位密码"
            autocomplete="new-password"
            @keyup.enter="submit"
          />
          <div class="form-tip">密码长度 6–64 位，请妥善保管</div>
        </el-form-item>
        <el-button type="primary" size="large" class="full-btn" :loading="submitting" @click="submit">
          {{ submitting ? '注册中…' : '注册并领取体验金' }}
        </el-button>
      </el-form>

      <div class="auth-footer">
        已有账号？
        <router-link to="/login" class="link">返回登录</router-link>
      </div>
    </div>
  </div>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { authApi } from '../api'
import { formatYuan } from '../utils/money'
import { toErrorInfo } from '../utils/error'

const router = useRouter()
const formRef = ref(null)
const submitting = ref(false)
const errorInfo = ref(null)

const form = reactive({
  username: '',
  nickname: '',
  password: ''
})

const rules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    {
      pattern: /^[A-Za-z0-9_]{3,20}$/,
      message: '用户名须为 3–20 位字母、数字或下划线',
      trigger: 'blur'
    }
  ],
  nickname: [{ required: true, message: '请输入昵称', trigger: 'blur' }],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 64, message: '密码长度须为 6–64 位', trigger: 'blur' }
  ]
}

async function submit() {
  if (submitting.value) return
  errorInfo.value = null
  try {
    await formRef.value.validate()
  } catch (e) {
    return
  }
  submitting.value = true
  try {
    const res = await authApi.register({
      username: form.username.trim(),
      password: form.password,
      nickname: form.nickname.trim()
    })
    const balanceText = formatYuan(res?.user?.balanceCents ?? 1000000)
    ElMessage.success(`注册成功！${balanceText} 测试币体验金已到账，请登录`)
    router.replace({ path: '/login', query: { username: form.username.trim(), registered: '1' } })
  } catch (err) {
    errorInfo.value = toErrorInfo(err)
    ElMessage.error(errorInfo.value.message)
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.auth-page {
  display: flex;
  justify-content: center;
  padding: 24px 0;
}
.auth-card {
  width: 100%;
  max-width: 420px;
  padding: 26px 26px 22px;
}
.auth-title {
  margin: 0 0 4px;
  font-size: 24px;
}
.auth-alert {
  margin: 12px 0;
}
.full-btn {
  width: 100%;
  margin-top: 4px;
}
.auth-footer {
  margin-top: 16px;
  text-align: center;
  color: var(--muted);
  font-size: 13px;
}
.link {
  color: var(--primary);
  font-weight: 600;
}
</style>
