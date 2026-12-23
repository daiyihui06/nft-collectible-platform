<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">我的藏品</h1>
        <p class="page-subtitle">仅当前持有（OWNED）与挂牌中（LISTED）的藏品可操作；链上成功才改归属，失败以返回错误为准</p>
      </div>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-alert
      v-if="actionError"
      type="error"
      show-icon
      class="block-alert"
      :title="actionError.status ? `操作失败（HTTP ${actionError.status}）` : '操作失败'"
      @close="actionError = null"
    >
      <div class="error-detail">{{ actionError.message }}</div>
      <div v-if="actionError.code" class="error-meta">错误码：{{ actionError.code }}</div>
    </el-alert>

    <section class="panel">
      <StateBlock
        :loading="loading"
        :error="error.message"
        :error-code="error.code"
        :error-status="error.status"
        :empty="!loading && !error.message && tokens.length === 0"
        empty-text="暂无持有或挂牌中的藏品（可去集市购买或进入盲盒抽取）"
        loading-text="正在加载我的藏品…"
        @retry="load"
      >
        <el-table :data="tokens" stripe>
          <el-table-column label="图片" width="90">
            <template #default="{ row }">
              <div class="thumb">
                <CidImage :cid="row.imageCid" :alt="row.seriesName" ratio="1 / 1" />
              </div>
            </template>
          </el-table-column>
          <el-table-column label="系列 / tokenId" min-width="200">
            <template #default="{ row }">
              <div class="series-name">{{ row.seriesName || '—' }}</div>
              <div class="muted mono">tokenId #{{ displayValue(row.tokenId) }} · 主键 id {{ row.id }}</div>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="130">
            <template #default="{ row }"><StatusTag kind="tokenStatus" :value="row.status" /></template>
          </el-table-column>
          <el-table-column label="价格" width="170">
            <template #default="{ row }">
              <div v-if="row.status === 'LISTED'">
                <span class="price-text">{{ formatYuan(row.resalePriceCents) }}</span>
                <div class="muted">挂牌价</div>
              </div>
              <div v-else>
                <span>{{ formatYuan(row.primaryPriceCents) }}</span>
                <div class="muted">系列一口价</div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="分类 / 版税" width="130">
            <template #default="{ row }">
              <div>{{ row.category || '—' }}</div>
              <div class="muted">版税 {{ row.royaltyPercent }}%</div>
            </template>
          </el-table-column>
          <el-table-column label="创作者" min-width="120">
            <template #default="{ row }">{{ row.creatorNickname || '—' }}</template>
          </el-table-column>
          <el-table-column label="更新时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.updatedAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" min-width="220" fixed="right">
            <template #default="{ row }">
              <div class="inline-actions">
                <template v-if="row.status === 'OWNED'">
                  <el-button type="primary" size="small" @click="openGift(row)">转赠</el-button>
                  <el-button size="small" @click="openList(row)">挂牌</el-button>
                </template>
                <template v-else-if="row.status === 'LISTED'">
                  <el-button
                    type="warning"
                    size="small"
                    :loading="actionBusyId === row.id && actionBusyType === 'unlist'"
                    :disabled="actionBusyId === row.id"
                    @click="handleUnlist(row)"
                  >
                    下架
                  </el-button>
                </template>
                <span v-else class="muted">当前状态无可用操作</span>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </StateBlock>
    </section>

    <!-- 转赠弹窗 -->
    <el-dialog v-model="giftVisible" title="转赠藏品" width="460px" :close-on-click-modal="false">
      <div v-if="currentRow" class="dialog-summary">
        <div><b>{{ currentRow.seriesName }}</b> 第 {{ currentRow.tokenId }} 号藏品</div>
        <div class="muted">当前持有者：您；转赠成功后不可撤销。</div>
      </div>
      <el-alert
        v-if="giftError"
        type="error"
        :closable="false"
        show-icon
        class="dialog-alert"
        :title="giftError.status ? `转赠失败（HTTP ${giftError.status}）` : '转赠失败'"
      >
        <div class="error-detail">{{ giftError.message }}</div>
        <div v-if="giftError.code" class="error-meta">错误码：{{ giftError.code }}</div>
      </el-alert>
      <el-form label-position="top">
        <el-form-item label="接收方用户名">
          <el-input v-model="giftToUsername" placeholder="请输入接收方用户名" maxlength="50" />
          <div class="form-tip">接收方须存在、未禁用；仅持有中（OWNED）藏品可转赠</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="giftBusy" @click="giftVisible = false">取消</el-button>
        <el-button type="primary" :loading="giftBusy" @click="submitGift">
          {{ giftBusy ? '转赠上链处理中…' : '确认转赠' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 挂牌弹窗 -->
    <el-dialog v-model="listVisible" title="挂牌出售" width="460px" :close-on-click-modal="false">
      <div v-if="currentRow" class="dialog-summary">
        <div><b>{{ currentRow.seriesName }}</b> 第 {{ currentRow.tokenId }} 号藏品</div>
        <div class="muted">挂牌后状态变为 LISTED，其他用户可按挂牌价购买；可随时下架。</div>
      </div>
      <el-alert
        v-if="listError"
        type="error"
        :closable="false"
        show-icon
        class="dialog-alert"
        :title="listError.status ? `挂牌失败（HTTP ${listError.status}）` : '挂牌失败'"
      >
        <div class="error-detail">{{ listError.message }}</div>
        <div v-if="listError.code" class="error-meta">错误码：{{ listError.code }}</div>
      </el-alert>
      <el-form label-position="top">
        <el-form-item label="挂牌价（元）">
          <el-input v-model="listPriceYuan" placeholder="如 200.00（最多两位小数）" />
          <div class="form-tip">页面输入单位元，提交时精确换算为整数分（priceCents）；必须大于 0</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="listBusy" @click="listVisible = false">取消</el-button>
        <el-button type="primary" :loading="listBusy" @click="submitList">
          {{ listBusy ? '提交中…' : '确认挂牌' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { myApi } from '../api'
import { auth } from '../stores/auth'
import StateBlock from '../components/StateBlock.vue'
import CidImage from '../components/CidImage.vue'
import StatusTag from '../components/StatusTag.vue'
import { formatYuan, parseYuanToCents } from '../utils/money'
import { displayValue, formatDateTime } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const loading = ref(true)
const tokens = ref([])
const error = ref({ message: '', code: '', status: 0 })
const actionError = ref(null)
const actionBusyId = ref(null)
const actionBusyType = ref('')

const currentRow = ref(null)
const giftVisible = ref(false)
const giftToUsername = ref('')
const giftError = ref(null)
const giftBusy = ref(false)

const listVisible = ref(false)
const listPriceYuan = ref('')
const listError = ref(null)
const listBusy = ref(false)

function resetErrorInfo(target) {
  target.message = ''
  target.code = ''
  target.status = 0
}

async function load() {
  loading.value = true
  resetErrorInfo(error.value)
  try {
    const res = await myApi.tokens()
    tokens.value = Array.isArray(res) ? res : []
  } catch (err) {
    const info = toErrorInfo(err)
    error.value = { message: info.message, code: info.code, status: info.status }
    tokens.value = []
  } finally {
    loading.value = false
  }
}

function openGift(row) {
  currentRow.value = row
  giftToUsername.value = ''
  giftError.value = null
  giftVisible.value = true
}

async function submitGift() {
  if (giftBusy.value) return
  const toUsername = giftToUsername.value.trim()
  if (!toUsername) {
    giftError.value = { message: '请输入接收方用户名', code: '', status: 0 }
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认将《${currentRow.value.seriesName}》第 ${currentRow.value.tokenId} 号藏品转赠给用户「${toUsername}」？转出后不可撤销。`,
      '确认转赠',
      { confirmButtonText: '确认转赠（不可撤销）', cancelButtonText: '取消', type: 'warning' }
    )
  } catch (e) {
    return
  }
  if (giftBusy.value) return
  giftBusy.value = true
  giftError.value = null
  try {
    const res = await myApi.gift(currentRow.value.id, { toUsername })
    ElMessage.success(`转赠成功，已转给 ${res.toUsername}，状态 ${res.status}`)
    giftVisible.value = false
    auth.refreshMe()
    await load()
  } catch (err) {
    const info = toErrorInfo(err)
    giftError.value = info
    ElMessage.error(info.message)
  } finally {
    giftBusy.value = false
  }
}

function openList(row) {
  currentRow.value = row
  listPriceYuan.value = ''
  listError.value = null
  listVisible.value = true
}

async function submitList() {
  if (listBusy.value) return
  const parsed = parseYuanToCents(listPriceYuan.value)
  if (!parsed.ok) {
    listError.value = { message: parsed.error, code: '', status: 0 }
    return
  }
  if (parsed.cents <= 0) {
    listError.value = { message: '挂牌价必须大于 0（单位：分）', code: '', status: 0 }
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认以 ${formatYuan(parsed.cents)} 测试币为《${currentRow.value.seriesName}》第 ${currentRow.value.tokenId} 号藏品挂牌？`,
      '确认挂牌',
      { confirmButtonText: '确认挂牌', cancelButtonText: '取消', type: 'warning' }
    )
  } catch (e) {
    return
  }
  if (listBusy.value) return
  listBusy.value = true
  listError.value = null
  try {
    const res = await myApi.listForSale(currentRow.value.id, { priceCents: parsed.cents })
    ElMessage.success(`挂牌成功，当前状态：${res.status}`)
    listVisible.value = false
    await load()
  } catch (err) {
    const info = toErrorInfo(err)
    listError.value = info
    ElMessage.error(info.message)
  } finally {
    listBusy.value = false
  }
}

async function handleUnlist(row) {
  if (actionBusyId.value) return
  try {
    await ElMessageBox.confirm(
      `确认下架《${row.seriesName}》第 ${row.tokenId} 号藏品？下架后恢复「持有中（OWNED）」，不再对外挂牌出售。`,
      '确认下架',
      { confirmButtonText: '确认下架', cancelButtonText: '取消', type: 'warning' }
    )
  } catch (e) {
    return
  }
  actionBusyId.value = row.id
  actionBusyType.value = 'unlist'
  actionError.value = null
  try {
    const res = await myApi.unlist(row.id)
    ElMessage.success(`已下架，当前状态：${res.status}`)
    await load()
  } catch (err) {
    const info = toErrorInfo(err)
    actionError.value = info
    ElMessage.error(info.message)
  } finally {
    actionBusyId.value = null
    actionBusyType.value = ''
  }
}

onMounted(load)
</script>

<style scoped>
.block-alert {
  border-radius: 10px;
}
.thumb {
  width: 56px;
  height: 56px;
  border-radius: 8px;
  overflow: hidden;
  border: 1px solid var(--border-soft);
}
.series-name {
  font-weight: 600;
}
.price-text {
  font-weight: 700;
  color: var(--primary);
}
.dialog-summary {
  margin-bottom: 10px;
  line-height: 1.7;
}
.dialog-alert {
  margin-bottom: 12px;
}
</style>
