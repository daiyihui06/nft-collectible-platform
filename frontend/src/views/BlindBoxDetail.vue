<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">盲盒详情</h1>
        <p class="page-subtitle">奖池构成、剩余数量与概率公开透明；只有链上转移成功后才揭晓抽中藏品</p>
      </div>
      <el-button @click="$router.push('/')">返回集市</el-button>
    </div>

    <StateBlock
      :loading="loading"
      :error="boxError.message"
      :error-code="boxError.code"
      :error-status="boxError.status"
      loading-text="正在加载盲盒奖池信息…"
      @retry="loadBox()"
    >
      <template v-if="box">
        <section class="panel box-head-card">
          <div class="box-head-left">
            <div class="box-badge">🎁 盲盒活动 #{{ box.id }}</div>
            <h2 class="box-title">{{ box.name }}</h2>
            <div class="inline-actions">
              <StatusTag kind="boxStatus" :value="box.status" />
              <el-tag type="warning" effect="plain">抽取价 {{ formatYuan(box.priceCents) }} 测试币</el-tag>
              <el-tag effect="plain">剩余 {{ box.remainingItems }} / 共 {{ box.totalItems }} 件</el-tag>
            </div>
            <div class="muted created-line">创建时间：{{ formatDateTime(box.createdAt) }}</div>
          </div>
          <div class="draw-box">
            <el-button
              type="primary"
              size="large"
              round
              :loading="drawing"
              :disabled="drawing || confirming || drawDisabled || waitingRetry"
              @click="handleDraw"
            >
              {{ drawing ? '抽取中，等待链上结果…' : waitingRetry ? '请先重试未确认抽取' : '抽一次' }}
            </el-button>
            <div v-if="waitingRetry" class="form-tip retry-first-tip">
              上次抽取请求未收到后端响应，请先点击下方「重试本次抽取（沿用同一幂等键）」
            </div>
            <div v-else-if="drawDisabledReason" class="form-tip">{{ drawDisabledReason }}</div>
            <div v-else class="form-tip">
              每次抽取需实名通过；点击将生成幂等键，同一次尝试重试复用同一 key；等待期间按钮禁用防连点
            </div>
          </div>
        </section>

        <el-alert
          v-if="drawError"
          type="error"
          :closable="false"
          show-icon
          class="draw-alert"
          :title="drawError.status ? `抽取失败（HTTP ${drawError.status}）` : '抽取失败'"
        >
          <div class="error-detail">{{ drawError.message }}</div>
          <div v-if="drawError.code" class="error-meta">错误码：{{ drawError.code }}</div>
          <div class="error-meta">
            本次抽取未返回成功结果，不揭晓藏品；资金与奖品状态以后端说明及「我的订单」记录为准。
          </div>
          <div v-if="canRetrySameKey && pendingDrawKey" class="retry-row">
            <el-button type="warning" size="small" :loading="drawing" @click="retrySameDraw">
              重试本次抽取（沿用同一幂等键）
            </el-button>
            <span class="form-tip">上次请求未收到后端响应；重试沿用同一 key，若上次已受理后端会按幂等拒绝，不会重复扣款</span>
          </div>
        </el-alert>

        <section v-if="result" class="panel reveal-card">
          <h3 class="section-title">🎉 抽取成功，揭晓你的藏品</h3>
          <div class="reveal-body">
            <div class="reveal-image">
              <CidImage :cid="result.imageCid" :alt="result.seriesName" ratio="1 / 1" />
            </div>
            <div class="reveal-info">
              <div class="reveal-name">{{ result.seriesName }} <span class="token-id">#{{ result.tokenId }}</span></div>
              <div class="inline-actions reveal-tags">
                <StatusTag kind="rarity" :value="result.rarity" />
                <StatusTag kind="orderStatus" :value="result.status" />
                <StatusTag kind="boxStatus" :value="result.boxStatus" />
              </div>
              <el-descriptions :column="1" border size="small">
                <el-descriptions-item label="订单号">{{ result.orderId }}</el-descriptions-item>
                <el-descriptions-item label="链上 tokenId">{{ result.tokenId }}</el-descriptions-item>
                <el-descriptions-item label="系列 ID">{{ result.seriesId }}</el-descriptions-item>
                <el-descriptions-item label="稀有度">{{ rarityLabel(result.rarity) }}</el-descriptions-item>
                <el-descriptions-item label="抽取价">{{ formatYuan(result.amountCents) }} 测试币</el-descriptions-item>
                <el-descriptions-item label="分账">
                  平台费 {{ formatYuan(result.feeCents) }} · 版税 {{ formatYuan(result.royaltyCents) }} · 创作者所得
                  {{ formatYuan(result.sellerIncomeCents) }}
                </el-descriptions-item>
                <el-descriptions-item label="txHash">
                  <CopyText v-if="result.txHash" :value="result.txHash" />
                  <span v-else>—（回执未知但已按链上 ownerOf 确认，未伪造哈希）</span>
                </el-descriptions-item>
                <el-descriptions-item label="区块号">{{ displayValue(result.blockNumber) }}</el-descriptions-item>
                <el-descriptions-item label="剩余奖品数">{{ result.remainingItems }} 件</el-descriptions-item>
              </el-descriptions>
            </div>
          </div>
        </section>

        <section class="panel">
          <h3 class="section-title">奖池稀有度构成与剩余概率</h3>
          <p class="form-tip probability-note">
            剩余概率 = 该稀有度剩余数量 ÷ 当前总剩余（{{ box.remainingItems }} 件），基于公开奖池实时计算；
            抽空后活动自动结束。
          </p>
          <el-table v-if="box.pool && box.pool.length" :data="box.pool" stripe>
            <el-table-column label="稀有度" width="140">
              <template #default="{ row }"><StatusTag kind="rarity" :value="row.rarity" /></template>
            </el-table-column>
            <el-table-column prop="total" label="该稀有度总数" width="140" />
            <el-table-column prop="remaining" label="剩余可抽" width="120" />
            <el-table-column label="当前剩余概率">
              <template #default="{ row }">
                <span class="prob-value">{{ rarityProbability(row) }}</span>
              </template>
            </el-table-column>
          </el-table>
          <div v-else class="empty-inline">奖池暂无奖品构成数据</div>
        </section>

        <section class="panel">
          <h3 class="section-title">奖池明细（共 {{ box.items?.length || 0 }} 件）</h3>
          <el-table v-if="box.items && box.items.length" :data="box.items" stripe max-height="360">
            <el-table-column prop="tokenId" label="链上 tokenId" width="130" />
            <el-table-column label="稀有度" width="130">
              <template #default="{ row }"><StatusTag kind="rarity" :value="row.rarity" /></template>
            </el-table-column>
            <el-table-column label="状态" width="130">
              <template #default="{ row }"><StatusTag kind="boxItemStatus" :value="row.status" /></template>
            </el-table-column>
          </el-table>
          <div v-else class="empty-inline">奖池中暂无奖品</div>
        </section>
      </template>
    </StateBlock>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { blindBoxApi } from '../api'
import { auth } from '../stores/auth'
import StateBlock from '../components/StateBlock.vue'
import CidImage from '../components/CidImage.vue'
import StatusTag from '../components/StatusTag.vue'
import CopyText from '../components/CopyText.vue'
import { formatYuan } from '../utils/money'
import { displayValue, formatDateTime, newIdempotencyKey, rarityLabel } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const route = useRoute()
const router = useRouter()

const loading = ref(true)
const box = ref(null)
const boxError = reactive({ message: '', code: '', status: 0 })

const drawing = ref(false)
const confirming = ref(false)
const result = ref(null)
const drawError = ref(null)
const pendingDrawKey = ref('')
const canRetrySameKey = ref(false)
// 存在待同键重试的未确认抽取时，主抽取按钮禁用，只允许走「重试（沿用同一幂等键）」
const waitingRetry = computed(() => canRetrySameKey.value && !!pendingDrawKey.value)

const drawDisabled = computed(() => {
  if (!box.value) return true
  return box.value.status !== 'ACTIVE' || Number(box.value.remainingItems) <= 0
})

const drawDisabledReason = computed(() => {
  if (!box.value) return ''
  if (box.value.status === 'ENDED') return '活动已结束，无法抽取'
  if (box.value.status !== 'ACTIVE') return `活动当前状态为「${box.value.status === 'DRAFT' ? '草稿' : box.value.status}」，不可抽取`
  if (Number(box.value.remainingItems) <= 0) return '奖池已抽空，无法抽取'
  return ''
})

function rarityProbability(row) {
  const remainingTotal = Number(box.value?.remainingItems || 0)
  if (!remainingTotal || !row || !row.remaining) return '0.0%'
  return `${((Number(row.remaining) / remainingTotal) * 100).toFixed(1)}%`
}

async function loadBox(silent = false) {
  if (!silent) {
    loading.value = true
    boxError.message = ''
    boxError.code = ''
    boxError.status = 0
  }
  try {
    const res = await blindBoxApi.detail(route.params.id)
    box.value = res
    boxError.message = ''
    boxError.code = ''
    boxError.status = 0
  } catch (err) {
    const info = toErrorInfo(err)
    if (!silent) {
      box.value = null
      boxError.message = info.message
      boxError.code = info.code
      boxError.status = info.status
    }
  } finally {
    if (!silent) loading.value = false
  }
}

function ensureLogin() {
  if (auth.token) return true
  ElMessage.warning('请先登录后再抽取盲盒')
  router.push({ path: '/login', query: { redirect: route.fullPath } })
  return false
}

async function handleDraw() {
  if (drawing.value || confirming.value) return
  if (waitingRetry.value) {
    ElMessage.warning('上次抽取请求未收到后端响应，请点击「重试本次抽取（沿用同一幂等键）」')
    return
  }
  if (drawDisabled.value) {
    ElMessage.warning(drawDisabledReason.value || '当前不可抽取')
    return
  }
  if (!ensureLogin()) return
  confirming.value = true
  try {
    await ElMessageBox.confirm(
      `确认花费 ${formatYuan(box.value.priceCents)} 测试币抽取一次？抽中结果以链上转移成功为准。`,
      '确认抽取盲盒',
      { confirmButtonText: '确认抽取', cancelButtonText: '取消', type: 'warning' }
    )
  } catch (e) {
    confirming.value = false
    return
  }
  confirming.value = false
  await doDraw(false)
}

async function retrySameDraw() {
  await doDraw(true)
}

async function doDraw(reuseKey) {
  if (drawing.value) return
  // 防御：未确认请求未处理前，禁止通过新尝试生成新幂等键绕过同键重试
  if (!reuseKey && waitingRetry.value) {
    ElMessage.warning('存在未确认的抽取请求，请先点击「重试本次抽取（沿用同一幂等键）」')
    return
  }
  if (!reuseKey) {
    result.value = null
    pendingDrawKey.value = newIdempotencyKey('draw-')
  }
  if (!pendingDrawKey.value) {
    pendingDrawKey.value = newIdempotencyKey('draw-')
  }
  drawing.value = true
  drawError.value = null
  canRetrySameKey.value = false
  try {
    const res = await blindBoxApi.draw(route.params.id, { idempotencyKey: pendingDrawKey.value })
    result.value = res
    pendingDrawKey.value = ''
    ElMessage.success('抽取成功，已揭晓藏品')
    auth.refreshMe()
    await loadBox(true)
  } catch (err) {
    const info = toErrorInfo(err)
    drawError.value = info
    if (err.isNetworkError) {
      // 网络超时/断连：保留同一幂等键，允许重试同一次抽取
      canRetrySameKey.value = true
      ElMessage.error(`抽取请求未收到后端响应：${info.message}`)
    } else {
      pendingDrawKey.value = ''
      canRetrySameKey.value = false
      ElMessage.error(info.message)
    }
    // 失败后按后端实时状态刷新奖池展示（不改变错误信息）
    await loadBox(true)
  } finally {
    drawing.value = false
  }
}

watch(
  () => route.params.id,
  () => {
    result.value = null
    drawError.value = null
    pendingDrawKey.value = ''
    canRetrySameKey.value = false
    loadBox()
  }
)
onMounted(() => loadBox())
</script>

<style scoped>
.box-head-card {
  display: flex;
  justify-content: space-between;
  gap: 20px;
  flex-wrap: wrap;
  background: linear-gradient(135deg, #ffffff 0%, #f8f5ff 100%);
}
.box-badge {
  color: var(--primary);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 0.5px;
}
.box-title {
  margin: 6px 0 10px;
  font-size: 24px;
}
.created-line {
  margin-top: 10px;
  font-size: 12px;
}
.draw-box {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  max-width: 360px;
}
.draw-alert {
  border-radius: 12px;
}
.retry-row {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.reveal-card {
  border: 1px solid #cfd2ff;
  background: linear-gradient(135deg, #faf9ff 0%, #ffffff 100%);
}
.reveal-body {
  display: grid;
  grid-template-columns: 220px 1fr;
  gap: 18px;
}
.reveal-image {
  border-radius: 12px;
  overflow: hidden;
  border: 1px solid var(--border-soft);
}
.reveal-name {
  font-size: 19px;
  font-weight: 800;
  margin-bottom: 10px;
}
.token-id {
  color: var(--primary);
}
.reveal-tags {
  margin-bottom: 12px;
}
.retry-first-tip {
  color: #b45309;
}
.probability-note {
  margin: 0 0 12px;
}
.prob-value {
  font-weight: 700;
  color: var(--primary);
}
@media (max-width: 720px) {
  .reveal-body {
    grid-template-columns: 1fr;
  }
}
</style>
