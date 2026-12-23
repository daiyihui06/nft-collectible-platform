import { createRouter, createWebHistory } from 'vue-router'
import { ElMessage } from 'element-plus'
import { auth } from '../stores/auth'

const routes = [
  {
    path: '/',
    name: 'market-home',
    component: () => import('../views/MarketHome.vue'),
    meta: { title: '集市与盲盒' }
  },
  {
    path: '/market/series/:id',
    name: 'series-detail',
    component: () => import('../views/SeriesDetail.vue'),
    meta: { title: '系列详情' }
  },
  {
    path: '/market/tokens/:tokenId',
    name: 'token-detail',
    component: () => import('../views/TokenDetail.vue'),
    meta: { title: '藏品详情' }
  },
  {
    path: '/blind-boxes/:id',
    name: 'blind-box-detail',
    component: () => import('../views/BlindBoxDetail.vue'),
    meta: { title: '盲盒详情' }
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('../views/LoginView.vue'),
    meta: { title: '登录' }
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('../views/RegisterView.vue'),
    meta: { title: '注册' }
  },
  {
    path: '/my/tokens',
    name: 'my-tokens',
    component: () => import('../views/MyTokens.vue'),
    meta: { title: '我的藏品', requiresAuth: true }
  },
  {
    path: '/my/orders',
    name: 'my-orders',
    component: () => import('../views/MyOrders.vue'),
    meta: { title: '我的订单', requiresAuth: true }
  },
  {
    path: '/creator',
    name: 'creator-center',
    component: () => import('../views/CreatorCenter.vue'),
    meta: { title: '创作者中心', requiresAuth: true }
  },
  {
    path: '/admin',
    name: 'admin',
    component: () => import('../views/AdminView.vue'),
    meta: { title: '管理后台', requiresAuth: true, requiresAdmin: true }
  },
  {
    path: '/chain',
    name: 'chain-status',
    component: () => import('../views/ChainStatus.vue'),
    meta: { title: '链状态' }
  },
  {
    path: '/me',
    name: 'profile',
    component: () => import('../views/ProfileView.vue'),
    meta: { title: '个人中心', requiresAuth: true }
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('../views/NotFound.vue'),
    meta: { title: '页面不存在' }
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior() {
    return { top: 0 }
  }
})

router.beforeEach(async (to) => {
  if (to.meta.requiresAuth) {
    if (!auth.token) {
      return { path: '/login', query: { redirect: to.fullPath } }
    }
    if (!auth.user) {
      try {
        await auth.fetchMe()
      } catch (e) {
        auth.clearSession()
        return { path: '/login', query: { redirect: to.fullPath } }
      }
    }
    if (to.meta.requiresAdmin && (!auth.user || auth.user.role !== 'ADMIN')) {
      ElMessage.error('无权访问管理后台（仅管理员可进入）')
      return { path: '/' }
    }
  }
  return true
})

router.afterEach((to) => {
  const base = 'NFT 数字藏品平台'
  document.title = to.meta?.title ? `${to.meta.title} · ${base}` : base
})

export default router
