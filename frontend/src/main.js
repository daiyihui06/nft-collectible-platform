import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import App from './App.vue'
import router from './router'
import { auth } from './stores/auth'
import { setAuthExpiredHandler } from './api/http'
import { ElMessage } from 'element-plus'
import './styles/main.css'

const app = createApp(App)
app.use(ElementPlus, { locale: zhCn })
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

// 401 / 禁用账号统一处理：清令牌、回登录页并带回跳地址
setAuthExpiredHandler((message) => {
  auth.clearSession()
  const current = router.currentRoute.value
  if (current.path !== '/login' && current.path !== '/register') {
    ElMessage.warning(message || '登录已失效，请重新登录')
    router.replace({ path: '/login', query: { redirect: current.fullPath } })
  }
})

// 启动时若本地有令牌，回库拉取当前用户（角色 / 状态 / 余额）
if (auth.token && !auth.user) {
  auth.fetchMe().catch(() => {})
}

app.use(router)
app.mount('#app')
