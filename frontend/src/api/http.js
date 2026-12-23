import axios from 'axios'
import { clearToken, getToken } from '../utils/storage'

const http = axios.create({
  baseURL: '/api',
  timeout: 30000
})

let authExpiredHandler = null

export function setAuthExpiredHandler(handler) {
  authExpiredHandler = handler
}

http.interceptors.request.use((config) => {
  const token = getToken()
  if (token) {
    config.headers = config.headers || {}
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response.data,
  (err) => {
    const status = err.response?.status || 0
    const data = err.response?.data || {}
    const code = data.code || ''
    let message = data.message
    if (!message) {
      if (err.code === 'ECONNABORTED') {
        message = '请求超时，未收到后端响应，请确认本次操作结果后再决定是否重试'
      } else if (!err.response) {
        message = '网络异常，无法连接后端服务，请稍后重试'
      } else {
        message = `请求失败（HTTP ${status}）`
      }
    }
    const normalized = new Error(message)
    normalized.status = status
    normalized.code = code
    normalized.path = data.path || ''
    normalized.isNetworkError = !err.response
    normalized.isTimeout = err.code === 'ECONNABORTED'
    normalized.raw = err

    const url = String(err.config?.url || '')
    const isAuthEndpoint = url.startsWith('/auth/login') || url.startsWith('/auth/register')
    if (status === 401 && !isAuthEndpoint) {
      clearToken()
      if (authExpiredHandler) authExpiredHandler(message || '登录已失效，请重新登录')
    } else if (status === 403 && code === 'ACCOUNT_DISABLED') {
      clearToken()
      if (authExpiredHandler) authExpiredHandler(message || '账号已被禁用，请联系管理员')
    }
    return Promise.reject(normalized)
  }
)

export default http
