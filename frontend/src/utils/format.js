import { formatYuan } from './money'

export function ipfsGatewayBase() {
  const configured = String(import.meta.env.VITE_IPFS_GATEWAY || '').trim()
  const base = configured || 'http://127.0.0.1:8080/ipfs'
  return base.replace(/\/+$/, '')
}

export function ipfsUrl(cid) {
  if (!cid) return ''
  return `${ipfsGatewayBase()}/${encodeURIComponent(String(cid).trim())}`
}

export function newIdempotencyKey(prefix = '') {
  let uuid
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    uuid = crypto.randomUUID()
  } else {
    const bytes = new Uint8Array(16)
    if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
      crypto.getRandomValues(bytes)
    } else {
      for (let i = 0; i < 16; i += 1) bytes[i] = Math.floor(Math.random() * 256)
    }
    bytes[6] = (bytes[6] & 0x0f) | 0x40
    bytes[8] = (bytes[8] & 0x3f) | 0x80
    const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
    uuid = `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
  }
  return `${prefix}${uuid}`.slice(0, 80)
}

export function formatDateTime(value) {
  if (!value) return '—'
  const s = String(value)
  return s.includes('T') ? s.replace('T', ' ').slice(0, 19) : s
}

export function displayValue(value) {
  if (value === null || value === undefined || value === '') return '—'
  return String(value)
}

export function formatPrice(cents) {
  if (cents === null || cents === undefined) return '—'
  return formatYuan(cents)
}

const LABELS = {
  role: {
    USER: '普通用户',
    ADMIN: '管理员'
  },
  creatorStatus: {
    NONE: '未申请',
    PENDING: '审核中',
    APPROVED: '已通过',
    REJECTED: '已驳回'
  },
  kycStatus: {
    NONE: '未实名',
    PENDING: '实名审核中',
    APPROVED: '已实名',
    REJECTED: '已驳回'
  },
  reviewStatus: {
    MINTING: '铸造中',
    PENDING: '待审核',
    APPROVED: '已通过',
    REJECTED: '已驳回',
    FAILED: '铸造失败'
  },
  tokenStatus: {
    MINTING: '铸造中',
    PENDING_REVIEW: '待审核',
    ON_SALE: '在售',
    OWNED: '持有中',
    LISTED: '挂牌中',
    IN_BLIND_BOX: '盲盒托管中',
    LOCKED: '处理中',
    REJECTED: '已驳回',
    FAILED: '铸造失败'
  },
  orderStatus: {
    PROCESSING: '处理中',
    COMPLETED: '已完成',
    FAILED: '失败'
  },
  orderType: {
    PRIMARY: '一口价首购',
    RESALE: '转售',
    BLIND_BOX: '盲盒抽取'
  },
  transferType: {
    MINT: '铸造',
    PRIMARY: '首购',
    RESALE: '转售',
    GIFT: '转赠',
    BLIND_BOX_IN: '盲盒入池',
    BLIND_BOX_DRAW: '盲盒抽取'
  },
  rarity: {
    COMMON: '普通',
    RARE: '稀有',
    HIDDEN: '隐藏款'
  },
  boxStatus: {
    DRAFT: '草稿',
    ACTIVE: '进行中',
    ENDED: '已结束'
  },
  boxItemStatus: {
    AVAILABLE: '可抽取',
    DRAWN: '已抽取'
  },
  applicationStatus: {
    PENDING: '待审核',
    APPROVED: '已通过',
    REJECTED: '已驳回'
  }
}

const TAG_TYPES = {
  role: { ADMIN: 'danger', USER: 'info' },
  creatorStatus: { APPROVED: 'success', PENDING: 'warning', REJECTED: 'danger', NONE: 'info' },
  kycStatus: { APPROVED: 'success', PENDING: 'warning', REJECTED: 'danger', NONE: 'info' },
  reviewStatus: { APPROVED: 'success', PENDING: 'warning', REJECTED: 'danger', FAILED: 'danger', MINTING: 'info' },
  tokenStatus: {
    ON_SALE: 'success',
    OWNED: 'primary',
    LISTED: 'warning',
    IN_BLIND_BOX: 'warning',
    LOCKED: 'warning',
    PENDING_REVIEW: 'warning',
    MINTING: 'info',
    REJECTED: 'danger',
    FAILED: 'danger'
  },
  orderStatus: { COMPLETED: 'success', PROCESSING: 'warning', FAILED: 'danger' },
  orderType: { PRIMARY: 'success', RESALE: 'warning', BLIND_BOX: 'primary' },
  transferType: { MINT: 'info', PRIMARY: 'success', RESALE: 'warning', GIFT: 'primary', BLIND_BOX_IN: 'warning', BLIND_BOX_DRAW: 'primary' },
  rarity: { COMMON: 'info', RARE: 'warning', HIDDEN: 'danger' },
  boxStatus: { ACTIVE: 'success', ENDED: 'info', DRAFT: 'warning' },
  boxItemStatus: { AVAILABLE: 'success', DRAWN: 'info' },
  applicationStatus: { APPROVED: 'success', PENDING: 'warning', REJECTED: 'danger' }
}

export function enumLabel(kind, value) {
  if (value === null || value === undefined || value === '') return '—'
  const map = LABELS[kind]
  if (!map) return String(value)
  // 未知枚举原样显示，不崩也不隐藏
  return map[value] || String(value)
}

export function enumTagType(kind, value) {
  const map = TAG_TYPES[kind]
  return (map && map[value]) || 'info'
}

export const roleLabel = (v) => enumLabel('role', v)
export const creatorStatusLabel = (v) => enumLabel('creatorStatus', v)
export const kycStatusLabel = (v) => enumLabel('kycStatus', v)
export const reviewStatusLabel = (v) => enumLabel('reviewStatus', v)
export const tokenStatusLabel = (v) => enumLabel('tokenStatus', v)
export const orderStatusLabel = (v) => enumLabel('orderStatus', v)
export const orderTypeLabel = (v) => enumLabel('orderType', v)
export const transferTypeLabel = (v) => enumLabel('transferType', v)
export const rarityLabel = (v) => enumLabel('rarity', v)
export const boxStatusLabel = (v) => enumLabel('boxStatus', v)
export const boxItemStatusLabel = (v) => enumLabel('boxItemStatus', v)
export const applicationStatusLabel = (v) => enumLabel('applicationStatus', v)
