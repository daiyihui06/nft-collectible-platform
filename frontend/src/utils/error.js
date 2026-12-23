export function toErrorInfo(err) {
  if (!err) {
    return { message: '操作失败', code: '', status: 0, isNetworkError: false, isTimeout: false }
  }
  return {
    message: err.message || err.code || '操作失败',
    code: err.code || '',
    status: err.status || 0,
    isNetworkError: !!err.isNetworkError,
    isTimeout: !!err.isTimeout
  }
}

export function errorMetaText(info) {
  const parts = []
  if (info.status) parts.push(`HTTP ${info.status}`)
  if (info.code) parts.push(`错误码 ${info.code}`)
  return parts.join(' · ')
}
