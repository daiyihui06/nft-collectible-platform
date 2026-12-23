<template>
  <div class="tab-pane">
    <div class="toolbar tab-toolbar">
      <el-select v-model="statusFilter" style="width: 180px" @change="load">
        <el-option label="全部状态" value="" />
        <el-option label="待审核 PENDING" value="PENDING" />
        <el-option label="已通过 APPROVED" value="APPROVED" />
        <el-option label="已驳回 REJECTED" value="REJECTED" />
        <el-option label="铸造失败 FAILED" value="FAILED" />
        <el-option label="铸造中 MINTING" value="MINTING" />
      </el-select>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-alert
      v-if="actionError"
      type="error"
      show-icon
      class="mb-12"
      :title="actionError.status ? `操作失败（HTTP ${actionError.status}）` : '操作失败'"
      @close="actionError = null"
    >
      <div class="error-detail">{{ actionError.message }}</div>
      <div v-if="actionError.code" class="error-meta">错误码：{{ actionError.code }}</div>
    </el-alert>

    <StateBlock
      :loading="loading"
      :error="error.message"
      :error-code="error.code"
      :error-status="error.status"
      :empty="!loading && !error.message && rows.length === 0"
      empty-text="暂无系列审核记录"
      loading-text="正在加载系列审核列表…"
      @retry="load"
    >
      <div class="series-review-list">
        <div v-for="row in rows" :key="row.id" class="review-card">
          <div class="review-thumb">
            <CidImage :cid="row.imageCid" :alt="row.name" ratio="1 / 1" />
          </div>
          <div class="review-main">
            <div class="review-head">
              <div>
                <span class="review-name">{{ row.name }}</span>
                <span class="muted"> #{{ row.id }} · {{ row.category }}</span>
              </div>
              <StatusTag kind="reviewStatus" :value="row.reviewStatus" />
            </div>
            <p class="review-desc">{{ row.description }}</p>
            <div class="review-meta">
              <span>一口价 {{ formatYuan(row.priceCents) }}</span>
              <span>发行 {{ row.editionCount }} 份</span>
              <span>版税 {{ row.royaltyPercent }}%</span>
              <span>创建 {{ formatDateTime(row.createdAt) }}</span>
            </div>
            <div class="review-cids">
              <span>图片 CID：<CopyText :value="row.imageCid" /></span>
              <span>元数据哈希：<CopyText :value="row.metadataHash" /></span>
            </div>
            <div class="token-chips">
              <span class="muted">各份：</span>
              <span v-for="t in row.tokens || []" :key="t.id ?? t.tokenId" class="token-chip">
                <span class="mono">#{{ displayValue(t.tokenId) }}</span>
                <StatusTag kind="tokenStatus" :value="t.status" />
              </span>
              <span v-if="!row.tokens || row.tokens.length === 0" class="muted">暂无份数</span>
            </div>
            <div v-if="row.reviewStatus === 'PENDING'" class="review-actions">
              <el-button
                type="success"
                size="small"
                :loading="busyKey === `${row.id}-approve`"
                :disabled="!!busyKey"
                @click="approve(row)"
              >
                通过并上架
              </el-button>
              <el-button
                type="danger"
                size="small"
                :loading="busyKey === `${row.id}-reject`"
                :disabled="!!busyKey"
                @click="reject(row)"
              >
                驳回
              </el-button>
            </div>
          </div>
        </div>
      </div>
    </StateBlock>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../../api'
import StateBlock from '../../components/StateBlock.vue'
import StatusTag from '../../components/StatusTag.vue'
import CidImage from '../../components/CidImage.vue'
import CopyText from '../../components/CopyText.vue'
import { formatYuan } from '../../utils/money'
import { displayValue, formatDateTime } from '../../utils/format'
import { toErrorInfo } from '../../utils/error'

const statusFilter = ref('')
const loading = ref(true)
const rows = ref([])
const error = reactive({ message: '', code: '', status: 0 })
const actionError = ref(null)
const busyKey = ref('')

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    const params = statusFilter.value ? { status: statusFilter.value } : {}
    const res = await adminApi.seriesReviewList(params)
    rows.value = Array.isArray(res) ? res : []
  } catch (err) {
    const info = toErrorInfo(err)
    error.message = info.message
    error.code = info.code
    error.status = info.status
    rows.value = []
  } finally {
    loading.value = false
  }
}

async function doReview(row, approved, reason) {
  if (busyKey.value) return
  busyKey.value = `${row.id}-${approved ? 'approve' : 'reject'}`
  actionError.value = null
  try {
    const payload = { seriesId: row.id, approved }
    if (reason) payload.reason = reason
    const res = await adminApi.reviewSeries(payload)
    ElMessage.success(`已${approved ? '通过并上架' : '驳回'}系列「${row.name}」，当前状态：${res.reviewStatus}`)
    await load()
  } catch (err) {
    const info = toErrorInfo(err)
    actionError.value = info
    ElMessage.error(info.message)
  } finally {
    busyKey.value = ''
  }
}

async function approve(row) {
  try {
    await ElMessageBox.confirm(
      `确认通过系列「${row.name}」（#${row.id}）？通过后其待审核份数将变为 ON_SALE 可在集市购买。`,
      '确认通过系列',
      { confirmButtonText: '确认通过', cancelButtonText: '取消', type: 'warning' }
    )
  } catch (e) {
    return
  }
  await doReview(row, true, '')
}

async function reject(row) {
  let reason
  try {
    const res = await ElMessageBox.prompt(`请填写驳回系列「${row.name}」的原因`, '驳回系列', {
      confirmButtonText: '确认驳回',
      cancelButtonText: '取消',
      inputType: 'textarea',
      inputPlaceholder: '驳回原因（必填，最长 500 字）',
      inputValidator: (v) => {
        if (!v || !v.trim()) return '请填写驳回原因'
        if (v.trim().length > 500) return '驳回原因最长 500 个字符'
        return true
      }
    })
    reason = res.value.trim()
  } catch (e) {
    return
  }
  await doReview(row, false, reason)
}

onMounted(load)
</script>

<style scoped>
.tab-toolbar {
  margin-bottom: 12px;
}
.mb-12 {
  margin-bottom: 12px;
}
.series-review-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.review-card {
  display: flex;
  gap: 14px;
  padding: 14px;
  border: 1px solid var(--border-soft);
  border-radius: 12px;
  background: #fff;
}
.review-thumb {
  width: 110px;
  height: 110px;
  flex: none;
  border-radius: 10px;
  overflow: hidden;
  border: 1px solid var(--border-soft);
}
.review-main {
  flex: 1;
  min-width: 0;
}
.review-head {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.review-name {
  font-weight: 700;
  font-size: 16px;
}
.review-desc {
  margin: 6px 0;
  color: #4b5563;
  white-space: pre-wrap;
}
.review-meta {
  display: flex;
  gap: 14px;
  flex-wrap: wrap;
  color: var(--muted);
  font-size: 12px;
  margin-bottom: 6px;
}
.review-cids {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 12px;
  color: var(--muted);
}
.token-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-top: 8px;
  font-size: 12px;
}
.token-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid var(--border-soft);
  background: #fafbff;
}
.review-actions {
  margin-top: 12px;
  display: flex;
  gap: 8px;
}
</style>
