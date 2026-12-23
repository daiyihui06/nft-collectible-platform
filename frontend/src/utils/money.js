/**
 * 金额工具：后端所有金额为 long 型整数「分」。
 * 展示时用整数除法/取余拼两位小数；提交时用字符串逐位解析成整数分，
 * 避免 Number("19.99") * 100 = 1998.9999999999998 一类浮点误差。
 */

export function formatYuan(cents) {
  const n = Number(cents)
  if (!Number.isFinite(n)) return '¥0.00'
  const safe = Math.trunc(n)
  const sign = safe < 0 ? '-' : ''
  const abs = Math.abs(safe)
  const whole = Math.floor(abs / 100)
  const frac = String(abs % 100).padStart(2, '0')
  return `${sign}¥${whole.toLocaleString('zh-CN')}.${frac}`
}

/** 仅用于输入框回填：整数分 -> 元字符串（不引入浮点误差） */
export function centsToYuanInput(cents) {
  const n = Number(cents)
  if (!Number.isFinite(n)) return ''
  const safe = Math.trunc(n)
  const sign = safe < 0 ? '-' : ''
  const abs = Math.abs(safe)
  return `${sign}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`
}

/**
 * 将用户输入的「元」字符串解析为整数「分」。
 * 只接受非负、最多两位小数的十进制字符串；解析过程全部是整数运算。
 * @returns {{ ok: boolean, cents?: number, error?: string }}
 */
export function parseYuanToCents(input) {
  const raw = String(input ?? '').trim()
  if (!raw) {
    return { ok: false, error: '请输入金额（单位：元）' }
  }
  if (!/^\d+(\.\d{1,2})?$/.test(raw)) {
    return { ok: false, error: '金额格式不正确：请输入非负数字，最多两位小数（如 19.90）' }
  }
  const [wholePart, fracPart = ''] = raw.split('.')
  const whole = Number(wholePart)
  if (!Number.isSafeInteger(whole)) {
    return { ok: false, error: '金额过大' }
  }
  const frac = Number((fracPart + '00').slice(0, 2))
  const cents = whole * 100 + frac
  if (!Number.isSafeInteger(cents)) {
    return { ok: false, error: '金额过大' }
  }
  return { ok: true, cents }
}
