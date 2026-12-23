<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">我的订单</h1>
        <p class="page-subtitle">我作为买家或卖家的全部订单；失败与处理中订单均保留展示，不隐藏</p>
      </div>
      <el-button @click="load">刷新</el-button>
    </div>

    <section class="panel">
      <StateBlock
        :loading="loading"
        :error="error.message"
        :error-code="error.code"
        :error-status="error.status"
        :empty="!loading && !error.message && pageData.content.length === 0"
        empty-text="暂无订单记录"
        loading-text="正在加载订单记录…"
        @retry="load"
      >
        <el-table :data="pageData.content" stripe>
          <el-table-column prop="id" label="订单号" width="90" />
          <el-table-column label="类型" width="130">
            <template #default="{ row }"><StatusTag kind="orderType" :value="row.orderType" /></template>
          </el-table-column>
          <el-table-column label="藏品" min-width="180">
            <template #default="{ row }">
              <div class="series-name">{{ row.seriesName || '—' }}</div>
              <div class="muted mono">tokenId #{{ displayValue(row.tokenId) }}</div>
            </template>
          </el-table-column>
          <el-table-column label="买家 / 卖家" min-width="170">
            <template #default="{ row }">
              <div>买家：{{ row.buyerUsername || '—' }}（{{ row.buyerId ?? '—' }}）</div>
              <div class="muted">卖家：{{ row.sellerUsername || '—' }}（{{ row.sellerId ?? '—' }}）</div>
            </template>
          </el-table-column>
          <el-table-column label="成交额" width="120">
            <template #default="{ row }">{{ formatYuan(row.amountCents) }}</template>
          </el-table-column>
          <el-table-column label="手续费" width="110">
            <template #default="{ row }">{{ formatYuan(row.feeCents) }}</template>
          </el-table-column>
          <el-table-column label="版税" width="110">
            <template #default="{ row }">{{ formatYuan(row.royaltyCents) }}</template>
          </el-table-column>
          <el-table-column label="卖家所得" width="120">
            <template #default="{ row }">{{ formatYuan(row.sellerIncomeCents) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }"><StatusTag kind="orderStatus" :value="row.status" /></template>
          </el-table-column>
          <el-table-column label="txHash" min-width="190">
            <template #default="{ row }">
              <CopyText v-if="row.txHash" :value="row.txHash" />
              <span v-else class="muted">—（未产生/不伪造）</span>
            </template>
          </el-table-column>
          <el-table-column label="区块号" width="100">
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
    </section>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { myApi } from '../api'
import StateBlock from '../components/StateBlock.vue'
import StatusTag from '../components/StatusTag.vue'
import CopyText from '../components/CopyText.vue'
import { formatYuan } from '../utils/money'
import { displayValue, formatDateTime } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const loading = ref(true)
const error = reactive({ message: '', code: '', status: 0 })
const page = ref(0)
const size = 10
const pageData = ref({ content: [], page: 0, size: 10, totalElements: 0, totalPages: 0 })

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    const res = await myApi.orders({ page: page.value, size })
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

onMounted(load)
</script>

<style scoped>
.series-name {
  font-weight: 600;
}
</style>
