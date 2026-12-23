<template>
  <header class="app-header">
    <div class="header-inner">
      <router-link to="/" class="brand">
        <span class="brand-mark">NFT</span>
        <span class="brand-name">数字藏品平台</span>
      </router-link>

      <nav class="nav">
        <router-link to="/" class="nav-link" :class="{ active: route.path === '/' || route.path.startsWith('/market') || route.path.startsWith('/blind-boxes') }">
          集市与盲盒
        </router-link>
        <router-link to="/chain" class="nav-link" :class="{ active: route.path === '/chain' }">
          链状态
        </router-link>
        <template v-if="auth.token">
          <router-link to="/my/tokens" class="nav-link" :class="{ active: route.path === '/my/tokens' }">
            我的藏品
          </router-link>
          <router-link to="/my/orders" class="nav-link" :class="{ active: route.path === '/my/orders' }">
            我的订单
          </router-link>
          <router-link to="/creator" class="nav-link" :class="{ active: route.path === '/creator' }">
            创作者中心
          </router-link>
          <router-link
            v-if="auth.user && auth.user.role === 'ADMIN'"
            to="/admin"
            class="nav-link"
            :class="{ active: route.path === '/admin' }"
          >
            管理后台
          </router-link>
          <router-link to="/me" class="nav-link" :class="{ active: route.path === '/me' }">
            个人中心
          </router-link>
        </template>
      </nav>

      <div class="header-right">
        <template v-if="auth.token && auth.user">
          <div class="user-chip" @click="router.push('/me')">
            <span class="nickname">{{ auth.user.nickname }}</span>
            <el-tag size="small" :type="auth.user.role === 'ADMIN' ? 'danger' : 'info'" effect="plain">
              {{ roleLabel(auth.user.role) }}
            </el-tag>
            <span class="balance">{{ formatYuan(auth.user.balanceCents) }}</span>
          </div>
          <el-button size="small" @click="handleLogout">退出</el-button>
        </template>
        <template v-else-if="auth.token">
          <span class="muted">加载账号中…</span>
        </template>
        <template v-else>
          <el-button size="small" @click="goLogin">登录</el-button>
          <el-button size="small" type="primary" @click="router.push('/register')">注册</el-button>
        </template>
      </div>
    </div>
  </header>
</template>

<script setup>
import { onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { auth } from '../stores/auth'
import { formatYuan } from '../utils/money'
import { roleLabel } from '../utils/format'

const route = useRoute()
const router = useRouter()

function handleLogout() {
  auth.logout()
  ElMessage.success('已退出登录')
  if (route.meta && route.meta.requiresAuth) {
    router.push('/')
  }
}

function goLogin() {
  if (route.path === '/login') return
  if (route.path === '/register') {
    router.push({ path: '/login', query: route.query.username ? { username: route.query.username } : {} })
    return
  }
  router.push({ path: '/login', query: { redirect: route.fullPath } })
}

onMounted(() => {
  if (auth.token && !auth.user) {
    auth.refreshMe()
  }
})

// 路由切换时刷新账号状态与余额（以后端为准）
watch(
  () => route.fullPath,
  () => {
    if (auth.token) auth.refreshMe()
  }
)
</script>

<style scoped>
.app-header {
  position: sticky;
  top: 0;
  z-index: 20;
  background: rgba(255, 255, 255, 0.94);
  backdrop-filter: blur(10px);
  border-bottom: 1px solid var(--border-soft);
}
.header-inner {
  max-width: 1240px;
  margin: 0 auto;
  padding: 10px 20px;
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}
.brand {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-weight: 800;
  font-size: 17px;
  color: var(--text);
  white-space: nowrap;
}
.brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 3px 8px;
  border-radius: 8px;
  background: linear-gradient(135deg, #5b5ce2, #8b5cf6);
  color: #fff;
  font-size: 12px;
  letter-spacing: 0.5px;
}
.nav {
  display: flex;
  align-items: center;
  gap: 4px;
  flex: 1;
  flex-wrap: wrap;
}
.nav-link {
  padding: 6px 10px;
  border-radius: 8px;
  color: #4b5563;
  font-size: 14px;
  transition: background 0.15s ease, color 0.15s ease;
  white-space: nowrap;
}
.nav-link:hover {
  background: var(--primary-soft);
  color: var(--primary);
}
.nav-link.active {
  background: var(--primary-soft);
  color: var(--primary);
  font-weight: 600;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.user-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: #f5f6ff;
  border: 1px solid #e6e8ff;
  cursor: pointer;
  white-space: nowrap;
}
.nickname {
  font-weight: 600;
  max-width: 110px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.balance {
  color: var(--primary);
  font-weight: 700;
  font-size: 13px;
}
@media (max-width: 760px) {
  .header-inner {
    gap: 8px;
    padding: 8px 12px;
  }
  .nav {
    order: 3;
    flex-basis: 100%;
  }
  .header-right {
    margin-left: auto;
  }
}
</style>
