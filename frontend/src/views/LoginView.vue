<template>
  <div class="auth-page">
    <div class="auth-card panel">
      <h1 class="auth-title">登录</h1>
      <p class="page-subtitle">登录后即可购买藏品、抽取盲盒、转赠与管理你的数字资产</p>

      <el-alert
        v-if="registered"
        type="success"
        :closable="false"
        show-icon
        title="注册成功，测试币体验金已到账，请登录"
        class="auth-alert"
      />

      <el-alert
        v-if="errorInfo"
        type="error"
        :closable="false"
        show-icon
        class="auth-alert"
        :title="errorInfo.status ? `登录失败（HTTP ${errorInfo.status}）` : '登录失败'"
      >
        <div class="error-detail">{{ errorInfo.message }}</div>
        <div v-if="errorInfo.code" class="error-meta">错误码：{{ errorInfo.code }}</div>
      </el-alert>

      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="submit">
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" placeholder="请输入用户名" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入密码"
            autocomplete="current-password"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-button type="primary" size="large" class="full-btn" :loading="submitting" @click="submit">
          {{ submitting ? '登录中…' : '登录' }}
        </el-button>
      </el-form>

      <div class="auth-footer">
        还没有账号？
        <router-link to="/register" class="link">立即注册（赠送 10,000 测试币）</router-link>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { auth } from '../stores/auth'
import { toErrorInfo } from '../utils/error'

const route = useRoute()
const router = useRouter()
const formRef = ref(null)
const submitting = ref(false)
const errorInfo = ref(null)
const registered = ref(false)

const form = reactive({
  username: '',
  password: ''
})

const rules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

function safeRedirect() {
  const target = route.query.redirect
  if (typeof target === 'string' && target.startsWith('/') && !target.startsWith('//')) {
    return target
  }
  return '/'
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
    await auth.login({ username: form.username.trim(), password: form.password })
    ElMessage.success('登录成功')
    router.replace(safeRedirect())
  } catch (err) {
    errorInfo.value = toErrorInfo(err)
    ElMessage.error(errorInfo.value.message)
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  if (typeof route.query.username === 'string') {
    form.username = route.query.username
  }
  registered.value = route.query.registered === '1'
  if (auth.token && auth.user) {
    router.replace(safeRedirect())
  }
})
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
