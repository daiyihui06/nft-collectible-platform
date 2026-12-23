<template>
  <div class="tab-pane">
    <div class="toolbar tab-toolbar">
      <el-select v-model="statusFilter" style="width: 160px" @change="handleSearch">
        <el-option label="全部状态" value="" />
        <el-option label="处理中 PROCESSING" value="PROCESSING" />
        <el-option label="已完成 COMPLETED" value="COMPLETED" />
        <el-option label="失败 FAILED" value="FAILED" />
      </el-select>
      <el-select v-model="typeFilter" style="width: 170px" @change="handleSearch">
        <el-option label="全部类型" value="" />
        <el-option label="一口价首购 PRIMARY" value="PRIMARY" />
        <el-option label="转售 RESALE" value="RESALE" />
        <el-option label="盲盒抽取 BLIND_BOX" value="BLIND_BOX" />
      </el-select>
      <el-button @click="load">刷新</el-button>
    </div>

    <StateBlock
      :loading="loading"
      :error="error.message"
      :error-code="error.code"
      :error-status="error.status"
      :empty="!loading && !error.message && pageData.content.length === 0"
      empty-text="没有符合条件的订单"
      loading-text="正在加载订单列表…"
      @retry="load"
    >
      <el-table :data="pageData.content" stripe>
        <el-table-column prop="id" label="订单号" width="80" />
        <el-table-column label="类型" width="120">
          <template #default="{ row }"><StatusTag kind="orderType" :value="row.orderType" /></template>
        </el-table-column>
        <el-table-column label="藏品" min-width="170">
          <template #default="{ row }">
            <div>{{ row.seriesName || '—' }}</div>
            <div class="muted mono">tokenId #{{ displayValue(row.tokenId) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="买家" min-width="110">
          <template #default="{ row }">
            {{ row.buyerUsername || '—' }}
            <span class="muted">#{{ row.buyerId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="卖家" min-width="110">
          <template #default="{ row }">
            {{ row.sellerUsername || '—' }}
            <span class="muted">#{{ row.sellerId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="成交额" width="110">
          <template #default="{ row }">{{ formatYuan(row.amountCents) }}</template>
        </el-table-column>
        <el-table-column label="手续费" width="100">
          <template #default="{ row }">{{ formatYuan(row.feeCents) }}</template>
        </el-table-column>
        <el-table-column label="版税" width="100">
          <template #default="{ row }">{{ formatYuan(row.royaltyCents) }}</template>
        </el-table-column>
        <el-table-column label="卖家所得" width="110">
          <template #default="{ row }">{{ formatYuan(row.sellerIncomeCents) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }"><StatusTag kind="orderStatus" :value="row.status" /></template>
        </el-table-column>
        <el-table-column label="txHash" min-width="190">
          <template #default="{ row }">
            <CopyText v-if="row.txHash" :value="row.txHash" />
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="区块号" width="90">
          <template #default="{ row }">{{ displayValue(row.blockNumber) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
      <div class="pagination-row">
        <el-pagination
          v-model:current-page="page"
          :page-size="size"
          :total="pageData.totalElements"
          layout="total, prev, pager, next"
          background
          @current-change="load"
        />
      </div>
    </StateBlock>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { adminApi } from '../../api'
import StateBlock from '../../components/StateBlock.vue'
import StatusTag from '../../components/StatusTag.vue'
import CopyText from '../../components/CopyText.vue'
import { formatYuan } from '../../utils/money'
import { displayValue, formatDateTime } from '../../utils/format'
import { toErrorInfo } from '../../utils/error'

const statusFilter = ref('')
const typeFilter = ref('')
const page = ref(0)
const size = 10
const loading = ref(true)
const error = reactive({ message: '', code: '', status: 0 })
const pageData = ref({ content: [], page: 0, size, totalElements: 0, totalPages: 0 })

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    const params = { page: page.value, size }
    if (statusFilter.value) params.status = statusFilter.value
    if (typeFilter.value) params.type = typeFilter.value
    const res = await adminApi.orders(params)
    pageData.value = {
      content: res.content || [],
      page: res.page ?? 0,
      size: res.size ?? size,
      totalElements: res.totalElements ?? 0,
      totalPages: res.totalPages ?? 0
    }
  } catch (err) {
    const info = toErrorInfo(err)
    error.message = info.message
    error.code = info.code
    error.status = info.status
    pageData.value = { content: [], page: 0, size, totalElements: 0, totalPages: 0 }
  } finally {
    loading.value = false
  }
}

function handleSearch() {
  page.value = 0
  load()
}

onMounted(load)
</script>

<style scoped>
.tab-toolbar {
  margin-bottom: 12px;
}
</style>
