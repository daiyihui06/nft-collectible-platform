import { reactive } from 'vue'
import { authApi } from '../api'
import { clearToken, getToken, setToken } from '../utils/storage'

export const auth = reactive({
  token: getToken(),
  user: null,

  async login(credentials) {
    const res = await authApi.login(credentials)
    setToken(res.token)
    this.token = res.token
    // 按任务书要求：登录成功后再拉取 GET /api/me，以后端当前角色/状态/余额为准
    await this.fetchMe()
    return this.user
  },

  async fetchMe() {
    if (!this.token) return null
    const user = await authApi.me()
    this.user = user
    return user
  },

  async refreshMe() {
    if (!this.token) return null
    try {
      return await this.fetchMe()
    } catch (e) {
      if (e.status === 401 || e.code === 'ACCOUNT_DISABLED') {
        this.clearSession()
      }
      return null
    }
  },

  clearSession() {
    clearToken()
    this.token = ''
    this.user = null
  },

  logout() {
    this.clearSession()
  }
})
