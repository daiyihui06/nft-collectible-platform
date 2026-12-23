<template>
  <div class="purchase-action">
    <el-button
      type="primary"
      :size="size"
      :loading="busy"
      :disabled="busy || confirming || !tokenId || waitingRetry"
      @click="handleClick"
    >
      {{ waitingRetry ? '请先重试未确认购买' : busy ? '购买处理中…' : label }}
    </el-button>
    <div v-if="priceCents !== null && priceCents !== undefined" class="price-hint">
      价格 {{ formatYuan(priceCents) }} 测试币
    </div>

    <el-alert
      v-if="errorInfo"
      type="error"
      :closable="false"
      show-icon
      class="action-alert"
      :title="errorInfo.status ? `购买失败（HTTP ${errorInfo.status}）` : '购买失败'"
    >
      <div class="error-detail">{{ errorInfo.message }}</div>
      <div v-if="errorInfo.code" class="error-meta">错误码：{{ errorInfo.code }}</div>
      <div v-if="canRetrySameKey && pendingAttempt" class="retry-row">
        <el-button
          type="warning"
          size="small"
          :loading="busy"
          @click="retrySameAttempt"
        >
          重试本次购买（沿用同一幂等键）
        </el-button>
        <span class="form-tip">上次请求未收到后端响应；重试沿用同一 key，后端若已受理不会重复扣款</span>
      </div>
    </el-alert>

    <el-alert
      v-if="successInfo"
      type="success"
      :closable="false"
      show-icon
      class="action-alert"
      title="购买成功"
    >
      <div class="error-detail">
        订单号 {{ successInfo.orderId }}，状态 {{ orderStatusLabel(successInfo.status) }}，
        成交额 {{ formatYuan(successInfo.amountCents) }}。
      </div>
      <div v-if="successInfo.txHash" class="error-meta mono">txHash: {{ successInfo.txHash }}</div>
      <div v-else class="error-meta">txHash 为空：链上结果未知但已按 ownerOf 核对定稿，未伪造哈希</div>
      <div v-if="successInfo.message" class="error-meta">{{ successInfo.message }}</div>
    </el-alert>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { myApi } from '../api'
import { auth } from '../stores/auth'
import { formatYuan } from '../utils/money'
import { orderStatusLabel, newIdempotencyKey } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const props = defineProps({
  tokenId: { type: [Number, String], required: true },
  priceCents: { type: Number, default: null },
  size: { type: String, default: 'default' },
  label: { type: String, default: '购买' }
})

const emit = defineEmits(['purchased'])

const router = useRouter()
const route = useRoute()
const busy = ref(false)
const confirming = ref(false)
const errorInfo = ref(null)
const successInfo = ref(null)
const pendingAttempt = ref(null)
const canRetrySameKey = ref(false)
// 存在待同键重试的未确认请求时，主购买按钮必须禁用，只允许走「重试（沿用同一幂等键）」
const waitingRetry = computed(() => canRetrySameKey.value && !!pendingAttempt.value)

function ensureLogin() {
  if (auth.token) return true
  ElMessage.warning('请先登录后再购买')
  router.push({ path: '/login', query: { redirect: route.fullPath } })
  return false
}

async function handleClick() {
  if (busy.value || confirming.value) return
  if (waitingRetry.value) {
    ElMessage.warning('上次购买请求未收到后端响应，请点击「重试本次购买（沿用同一幂等键）」')
    return
  }
  if (!ensureLogin()) return
  confirming.value = true
  try {
    await ElMessageBox.confirm(
      `确认花费 ${formatYuan(props.priceCents ?? 0)} 测试币购买该藏品？`,
      '确认购买',
      {
        confirmButtonText: '确认购买',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )
  } catch (e) {
    confirming.value = false
    return
  }
  confirming.value = false
  await doPurchase(false)
}

async function retrySameAttempt() {
  await doPurchase(true)
}

async function doPurchase(reuseKey) {
  if (busy.value) return
  // 防御：未确认请求未处理前，禁止通过新尝试生成新幂等键绕过同键重试
  if (!reuseKey && waitingRetry.value) {
    ElMessage.warning('存在未确认的购买请求，请先点击「重试本次购买（沿用同一幂等键）」')
    return
  }
  const numericTokenId = Number(props.tokenId)
  let key
  if (reuseKey && pendingAttempt.value && pendingAttempt.value.tokenId === numericTokenId) {
    key = pendingAttempt.value.key
  } else {
    key = newIdempotencyKey('purchase-')
    pendingAttempt.value = { tokenId: numericTokenId, key }
  }
  busy.value = true
  errorInfo.value = null
  successInfo.value = null
  canRetrySameKey.value = false
  try {
    const res = await myApi.purchase({ tokenId: numericTokenId, idempotencyKey: key })
    successInfo.value = res
    pendingAttempt.value = null
    ElMessage.success(res.message || '购买成功')
    auth.refreshMe()
    emit('purchased', res)
  } catch (err) {
    const info = toErrorInfo(err)
    errorInfo.value = info
    if (err.isNetworkError) {
      // 网络超时/断连：保留同一幂等键，允许用户重试本次购买
      canRetrySameKey.value = true
      ElMessage.error(`购买请求未收到后端响应：${info.message}`)
    } else {
      // 后端已明确响应错误：本次尝试结束，下次点击生成新幂等键
      pendingAttempt.value = null
      canRetrySameKey.value = false
      ElMessage.error(info.message)
    }
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.purchase-action {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: flex-start;
}
.price-hint {
  font-size: 12px;
  color: var(--muted);
}
.action-alert {
  margin-top: 6px;
  width: 100%;
}
.retry-row {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
</style>
