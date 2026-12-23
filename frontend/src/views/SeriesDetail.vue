<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">系列详情</h1>
        <p class="page-subtitle">限量发行 · 链上确权 · 流转记录实时可查</p>
      </div>
      <el-button @click="$router.push('/')">返回集市</el-button>
    </div>

    <StateBlock
      :loading="loading"
      :error="error.message"
      :error-code="error.code"
      :error-status="error.status"
      loading-text="正在加载系列详情与链上信息…"
      @retry="load"
    >
      <template v-if="detail">
        <section class="panel detail-top">
          <div class="cover-wrap">
            <CidImage :cid="detail.imageCid" :alt="detail.name" ratio="1 / 1" />
          </div>
          <div class="info-wrap">
            <div class="title-row">
              <h2 class="series-name">{{ detail.name }}</h2>
              <StatusTag kind="reviewStatus" :value="detail.reviewStatus" />
            </div>
            <div class="tag-row">
              <el-tag effect="plain">{{ detail.category }}</el-tag>
              <el-tag type="warning" effect="plain">版税 {{ detail.royaltyPercent }}%</el-tag>
            </div>
            <p class="description">{{ detail.description }}</p>

            <div class="price-panel">
              <div>
                <div class="muted">一口价（首购）</div>
                <div class="big-price">{{ formatYuan(detail.priceCents) }} <span class="unit">测试币 / 份</span></div>
              </div>
              <div class="stat-box">
                <div class="muted">剩余可售 / 发行量</div>
                <div class="stat-value">{{ detail.remainingCount }} / {{ detail.editionCount }} 份</div>
              </div>
              <div class="stat-box">
                <div class="muted">链上总发行 totalSupply</div>
                <div class="stat-value">{{ detail.chain?.onChainTotalSupply ?? '—' }}</div>
              </div>
            </div>

            <el-descriptions :column="1" border size="small" class="meta-desc">
              <el-descriptions-item label="创作者">
                {{ detail.creator?.nickname || '—' }}（{{ detail.creator?.username || '—' }}）
                <div class="sub-line">链上地址：<CopyText :value="detail.creator?.chainAddress" /></div>
              </el-descriptions-item>
              <el-descriptions-item label="合约地址">
                <CopyText :value="detail.chain?.contractAddress" />
              </el-descriptions-item>
              <el-descriptions-item label="群组 ID">{{ displayValue(detail.chain?.groupId) }}</el-descriptions-item>
              <el-descriptions-item label="图片 CID">
                <CopyText :value="detail.imageCid" />
              </el-descriptions-item>
              <el-descriptions-item label="元数据 CID">
                <CopyText :value="detail.metadataCid" />
              </el-descriptions-item>
              <el-descriptions-item label="元数据 SHA-256">
                <CopyText :value="detail.metadataHash" />
              </el-descriptions-item>
              <el-descriptions-item label="创建时间">{{ formatDateTime(detail.createdAt) }}</el-descriptions-item>
            </el-descriptions>
          </div>
        </section>

        <section class="panel">
          <h3 class="section-title">每份藏品（共 {{ detail.tokens?.length || 0 }} 份）</h3>
          <el-table v-if="detail.tokens && detail.tokens.length" :data="detail.tokens" stripe>
            <el-table-column prop="tokenId" label="链上 tokenId" width="120">
              <template #default="{ row }">{{ displayValue(row.tokenId) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="130">
              <template #default="{ row }"><StatusTag kind="tokenStatus" :value="row.status" /></template>
            </el-table-column>
            <el-table-column label="当前持有者" min-width="190">
              <template #default="{ row }">
                <div>{{ row.ownerUsername || '—' }}</div>
                <div v-if="row.ownerChainAddress" class="mono muted">{{ row.ownerChainAddress }}</div>
              </template>
            </el-table-column>
            <el-table-column label="挂牌价" width="130">
              <template #default="{ row }">
                {{ row.resalePriceCents !== null && row.resalePriceCents !== undefined ? formatYuan(row.resalePriceCents) : '—' }}
              </template>
            </el-table-column>
            <el-table-column label="操作" min-width="260">
              <template #default="{ row }">
                <div class="token-actions">
                  <el-button
                    v-if="row.tokenId"
                    link
                    type="primary"
                    @click="$router.push(`/market/tokens/${row.tokenId}`)"
                  >
                    查看藏品详情
                  </el-button>
                  <PurchaseAction
                    v-if="row.tokenId && (row.status === 'ON_SALE' || row.status === 'LISTED')"
                    :token-id="row.tokenId"
                    :price-cents="row.status === 'LISTED' ? (row.resalePriceCents ?? detail.priceCents) : detail.priceCents"
                    @purchased="handlePurchased"
                  />
                </div>
              </template>
            </el-table-column>
          </el-table>
          <div v-else class="empty-inline">该系列暂无可展示的份数</div>
        </section>

        <section class="panel">
          <h3 class="section-title">链上记录（ownerOf / getToken 实时查询）</h3>
          <el-table v-if="detail.chain?.tokens?.length" :data="detail.chain.tokens" stripe>
            <el-table-column prop="tokenId" label="tokenId" width="110" />
            <el-table-column label="链上存在" width="100">
              <template #default="{ row }">
                <el-tag :type="row.exists ? 'success' : 'danger'" size="small">{{ row.exists ? '是' : '否' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="链上持有者 owner" min-width="260">
              <template #default="{ row }"><CopyText :value="row.owner" /></template>
            </el-table-column>
            <el-table-column label="链上创作者" min-width="260">
              <template #default="{ row }"><CopyText :value="row.creator" /></template>
            </el-table-column>
            <el-table-column label="铸造时间" width="170">
              <template #default="{ row }">{{ formatChainTime(row.mintedAt) }}</template>
            </el-table-column>
          </el-table>
          <div v-else class="empty-inline">暂无链上记录</div>
        </section>

        <section class="panel">
          <h3 class="section-title">流转历史</h3>
          <div v-if="detail.transferHistory && detail.transferHistory.length" class="history-list">
            <div v-for="rec in detail.transferHistory" :key="rec.id" class="history-item">
              <div class="history-dot"></div>
              <div class="history-main">
                <div class="history-head">
                  <div class="inline-actions">
                    <StatusTag kind="transferType" :value="rec.recordType" />
                    <span class="muted">tokenId #{{ rec.tokenId }}</span>
                    <span>{{ rec.fromUsername || '（无转出方/铸造）' }} → {{ rec.toUsername || '—' }}</span>
                  </div>
                  <span class="muted">{{ formatDateTime(rec.createdAt) }}</span>
                </div>
                <div class="history-meta">
                  <span>区块号：{{ displayValue(rec.blockNumber) }}</span>
                  <span>txHash：<CopyText v-if="rec.txHash" :value="rec.txHash" /><span v-else>—（为空不伪造）</span></span>
                </div>
              </div>
            </div>
          </div>
          <div v-else class="empty-inline">暂无流转记录</div>
        </section>
      </template>
    </StateBlock>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { marketApi } from '../api'
import { auth } from '../stores/auth'
import StateBlock from '../components/StateBlock.vue'
import CidImage from '../components/CidImage.vue'
import StatusTag from '../components/StatusTag.vue'
import CopyText from '../components/CopyText.vue'
import PurchaseAction from '../components/PurchaseAction.vue'
import { formatYuan } from '../utils/money'
import { displayValue, formatDateTime } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const route = useRoute()
const loading = ref(true)
const detail = ref(null)
const error = reactive({ message: '', code: '', status: 0 })

function formatChainTime(value) {
  if (value === null || value === undefined || value === '') return '—'
  const n = Number(value)
  if (!Number.isFinite(n)) return String(value)
  if (n <= 0) return '—'
  const ms = n > 1e12 ? n : n * 1000
  const d = new Date(ms)
  if (Number.isNaN(d.getTime())) return String(value)
  return d.toLocaleString('zh-CN', { hour12: false })
}

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    detail.value = await marketApi.getSeries(route.params.id)
  } catch (err) {
    const info = toErrorInfo(err)
    error.message = info.message
    error.code = info.code
    error.status = info.status
    detail.value = null
  } finally {
    loading.value = false
  }
}

function handlePurchased() {
  auth.refreshMe()
  load()
}

watch(
  () => route.params.id,
  () => load()
)
onMounted(load)
</script>

<style scoped>
.detail-top {
  display: grid;
  grid-template-columns: minmax(240px, 360px) 1fr;
  gap: 22px;
}
.cover-wrap {
  border-radius: 14px;
  overflow: hidden;
  border: 1px solid var(--border-soft);
}
.title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.series-name {
  margin: 0;
  font-size: 23px;
}
.tag-row {
  margin: 10px 0;
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.description {
  color: #4b5563;
  white-space: pre-wrap;
  margin: 10px 0 14px;
}
.price-panel {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  align-items: stretch;
  padding: 14px;
  border-radius: 12px;
  background: #f7f8ff;
  margin-bottom: 14px;
}
.big-price {
  font-size: 24px;
  font-weight: 800;
  color: var(--primary);
}
.unit {
  font-size: 12px;
  font-weight: 500;
  color: var(--muted);
}
.stat-box {
  min-width: 140px;
  padding-left: 16px;
  border-left: 1px solid #e3e6f5;
}
.stat-value {
  font-size: 16px;
  font-weight: 700;
  margin-top: 2px;
}
.meta-desc {
  margin-top: 4px;
}
.sub-line {
  margin-top: 4px;
}
.token-actions {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: flex-start;
}
.history-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.history-item {
  display: flex;
  gap: 10px;
  padding-left: 4px;
}
.history-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: var(--primary);
  margin-top: 7px;
  flex: none;
}
.history-main {
  flex: 1;
  border: 1px solid var(--border-soft);
  border-radius: 10px;
  padding: 10px 12px;
  background: #fff;
}
.history-head {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.history-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  color: var(--muted);
  font-size: 12px;
  margin-top: 6px;
}
@media (max-width: 860px) {
  .detail-top {
    grid-template-columns: 1fr;
  }
}
</style>
