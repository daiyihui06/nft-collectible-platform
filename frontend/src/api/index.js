import http from './http'

export const authApi = {
  register: (data) => http.post('/auth/register', data),
  login: (data) => http.post('/auth/login', data),
  me: () => http.get('/me'),
  submitKyc: (data) => http.post('/me/kyc', data),
  notifications: () => http.get('/me/notifications'),
  readAllNotifications: () => http.post('/me/notifications/read-all')
}

export const marketApi = {
  listSeries: (params) => http.get('/market/series', { params }),
  getSeries: (id) => http.get(`/market/series/${id}`),
  getToken: (tokenId) => http.get(`/market/tokens/${tokenId}`)
}

export const myApi = {
  tokens: () => http.get('/my/tokens'),
  orders: (params) => http.get('/my/orders', { params }),
  gift: (id, data) => http.post(`/my/tokens/${id}/gift`, data),
  listForSale: (id, data) => http.post(`/my/tokens/${id}/list`, data),
  unlist: (id) => http.post(`/my/tokens/${id}/unlist`),
  purchase: (data) => http.post('/orders/purchase', data, { timeout: 60000 })
}

export const creatorApi = {
  apply: (data) => http.post('/creator/apply', data),
  mint: (formData) =>
    http.post('/creator/mint', formData, {
      timeout: 180000,
      headers: { 'Content-Type': 'multipart/form-data' }
    }),
  series: () => http.get('/creator/series'),
  sales: () => http.get('/creator/sales')
}

export const blindBoxApi = {
  list: () => http.get('/blind-boxes'),
  detail: (id) => http.get(`/blind-boxes/${id}`),
  draw: (id, data) => http.post(`/blind-boxes/${id}/draw`, data, { timeout: 60000 })
}

export const adminApi = {
  creatorApplications: (params) => http.get('/admin/creator-applications', { params }),
  reviewCreatorApplication: (data) => http.post('/admin/creator-applications', data),
  kycList: (params) => http.get('/admin/kyc', { params }),
  reviewKyc: (data) => http.post('/admin/kyc', data),
  seriesReviewList: (params) => http.get('/admin/series/review', { params }),
  reviewSeries: (data) => http.post('/admin/series/review', data),
  users: (params) => http.get('/admin/users', { params }),
  disableUser: (id, data) => http.post(`/admin/users/${id}/disable`, data),
  orders: (params) => http.get('/admin/orders', { params }),
  stats: () => http.get('/admin/stats'),
  createBox: (data) => http.post('/admin/blind-boxes', data),
  addBoxItems: (id, data) => http.post(`/admin/blind-boxes/${id}/items`, data, { timeout: 120000 }),
  activateBox: (id) => http.post(`/admin/blind-boxes/${id}/activate`)
}

export const chainApi = {
  status: () => http.get('/chain/status')
}
