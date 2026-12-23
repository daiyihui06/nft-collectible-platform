<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">藏品详情</h1>
        <p class="page-subtitle">持有者以链上 ownerOf 为准；若链上与平台记录不一致，将明确报错而不展示猜测结果</p>
      </div>
      <el-button @click="$router.back()">返回</el-button>
    </div>

    <StateBlock
      :loading="loading"
      :error="error.message"
      :error-code="error.code"
      :error-status="error.status"
      loading-text="正在加载藏品详情并核对链上 ownerOf…"
      @retry="load"
    >
      <template v-if="detail">
        <section class="panel token-top">
          <div class="image-col">
            <CidImage :cid="detail.imageCid" :alt="detail.seriesName" ratio="1 / 1" />
          </div>
          <div class="info-col">
            <div class="title-row">
              <h2 class="token-name">{{ detail.seriesName }} <span class="token-id">#{{ detail.tokenId }}</span></h2>
              <StatusTag kind="tokenStatus" :value="detail.status" />
            </div>
            <div class="tag-row">
              <el-tag effect="plain">{{ detail.category }}</el-tag>
              <el-tag type="warning" effect="plain">版税 {{ detail.royaltyPercent }}%</el-tag>
              <el-tag type="info" effect="plain">数据库主键 id {{ detail.id }}</el-tag>
            </div>
            <p class="description">{{ detail.description }}</p>

            <div class="price-row">
              <div class="price-box">
                <div class="muted">一口价（首购）</div>
                <div class="big-price">{{ formatYuan(detail.primaryPriceCents) }}</div>
              </div>
              <div class="price-box">
                <div class="muted">挂牌价（转售）</div>
                <div class="big-price">
                  {{ detail.resalePriceCents !== null && detail.resalePriceCents !== undefined ? formatYuan(detail.resalePriceCents) : '未挂牌' }}
                </div>
              </div>
              <div v-if="detail.tokenId && (detail.status === 'ON_SALE' || detail.status === 'LISTED')" class="buy-box">
                <PurchaseAction
                  :token-id="detail.tokenId"
                  :price-cents="detail.status === 'LISTED' ? (detail.resalePriceCents ?? detail.primaryPriceCents) : detail.primaryPriceCents"
                  @purchased="handlePurchased"
                />
              </div>
            </div>

            <el-alert
              v-if="detail.status !== 'ON_SALE' && detail.status !== 'LISTED'"
              type="info"
              :closable="false"
              show-icon
              title="当前状态不可购买"
              :description="`该藏品当前状态为「${tokenStatusLabel(detail.status)}」，仅 ON_SALE（在售）或 LISTED（挂牌中）可购买。`"
              class="no-buy-tip"
            />

            <el-descriptions :column="1" border size="small">
              <el-descriptions-item label="创作者">
                {{ detail.creator?.nickname || '—' }}（{{ detail.creator?.username || '—' }}）
                <div class="sub-line">链上地址：<CopyText :value="detail.creator?.chainAddress" /></div>
              </el-descriptions-item>
              <el-descriptions-item label="平台记录持有者">
                {{ detail.owner?.nickname || '—' }}（{{ detail.owner?.username || '—' }}）
                <div class="sub-line">链上地址：<CopyText :value="detail.owner?.chainAddress" /></div>
              </el-descriptions-item>
              <el-descriptions-item label="链上 ownerOf（校验通过）">
                <CopyText :value="detail.chainOwner" />
              </el-descriptions-item>
              <el-descriptions-item label="图片 CID"><CopyText :value="detail.imageCid" /></el-descriptions-item>
              <el-descriptions-item label="元数据 CID"><CopyText :value="detail.metadataCid" /></el-descriptions-item>
              <el-descriptions-item label="元数据 SHA-256"><CopyText :value="detail.metadataHash" /></el-descriptions-item>
              <el-descriptions-item label="创建 / 更新时间">
                {{ formatDateTime(detail.createdAt) }} / {{ formatDateTime(detail.updatedAt) }}
              </el-descriptions-item>
            </el-descriptions>
          </div>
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
                    <span>{{ rec.fromUsername || '（无转出方/铸造）' }} → {{ rec.toUsername || '—' }}</span>
                    <span class="muted">tokenId #{{ rec.tokenId }}</span>
                  </div>
                  <span class="muted">{{ formatDateTime(rec.createdAt) }}</span>
                </div>
                <div class="history-meta">
                  <span>区块号：{{ displayValue(rec.blockNumber) }}</span>
                  <span>
                    txHash：
                    <CopyText v-if="rec.txHash" :value="rec.txHash" />
                    <template v-else>—（为空不伪造）</template>
                  </span>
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
import { displayValue, formatDateTime, tokenStatusLabel } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const route = useRoute()
const loading = ref(true)
const detail = ref(null)
const error = reactive({ message: '', code: '', status: 0 })

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    detail.value = await marketApi.getToken(route.params.tokenId)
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
  () => route.params.tokenId,
  () => load()
)
onMounted(load)
</script>

<style scoped>
.token-top {
  display: grid;
  grid-template-columns: minmax(240px, 360px) 1fr;
  gap: 22px;
}
.image-col {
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
.token-name {
  margin: 0;
  font-size: 23px;
}
.token-id {
  color: var(--primary);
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
.price-row {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  align-items: flex-start;
  padding: 14px;
  border-radius: 12px;
  background: #f7f8ff;
  margin-bottom: 14px;
}
.price-box {
  min-width: 140px;
}
.big-price {
  font-size: 21px;
  font-weight: 800;
  color: var(--primary);
}
.buy-box {
  margin-left: auto;
}
.no-buy-tip {
  margin-bottom: 14px;
}
.sub-line {
  margin-top: 4px;
}
.history-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.history-item {
  display: flex;
  gap: 10px;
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
  .token-top {
    grid-template-columns: 1fr;
  }
  .buy-box {
    margin-left: 0;
  }
}
</style>
