<template>
  <div class="tab-pane">
    <div class="inline-actions tab-toolbar">
      <el-button type="primary" :loading="loading" @click="load">刷新统计</el-button>
      <span class="muted">数据来自平台实时数据库聚合</span>
    </div>

    <StateBlock
      :loading="loading"
      :error="error.message"
      :error-code="error.code"
      :error-status="error.status"
      loading-text="正在加载统计数据…"
      @retry="load"
    >
      <template v-if="data">
        <div class="stat-grid">
          <div class="stat-card">
            <div class="stat-label">用户数</div>
            <div class="stat-value">{{ data.totalUsers }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">已通过创作者</div>
            <div class="stat-value">{{ data.approvedCreators }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">待审创作者申请</div>
            <div class="stat-value">{{ data.pendingCreatorApplications }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">待审实名</div>
            <div class="stat-value">{{ data.pendingKyc }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">藏品总数</div>
            <div class="stat-value">{{ totalTokens }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">订单总数</div>
            <div class="stat-value">{{ data.totalOrders }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">处理中订单</div>
            <div class="stat-value">{{ data.processingOrders }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">已完成订单</div>
            <div class="stat-value">{{ data.completedOrders }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">失败订单</div>
            <div class="stat-value">{{ data.failedOrders }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">盲盒活动数</div>
            <div class="stat-value">{{ data.blindBoxCount }}</div>
          </div>
        </div>

        <div class="money-grid">
          <div class="money-card">
            <div class="stat-label">已完成成交额</div>
            <div class="money-value">{{ formatYuan(data.completedVolumeCents) }}</div>
          </div>
          <div class="money-card">
            <div class="stat-label">平台手续费</div>
            <div class="money-value">{{ formatYuan(data.completedFeeCents) }}</div>
          </div>
          <div class="money-card">
            <div class="stat-label">创作者版税</div>
            <div class="money-value">{{ formatYuan(data.completedRoyaltyCents) }}</div>
          </div>
          <div class="money-card">
            <div class="stat-label">卖家所得合计</div>
            <div class="money-value">{{ formatYuan(data.completedSellerIncomeCents) }}</div>
          </div>
        </div>

        <div class="maps-grid">
          <div class="map-card">
            <h4>系列审核状态分布</h4>
            <div class="map-list">
              <div v-for="[k, v] in mapEntries(data.seriesByStatus)" :key="k" class="map-item">
                <span>{{ enumLabel('reviewStatus', k) }}</span>
                <b>{{ v }}</b>
              </div>
            </div>
          </div>
          <div class="map-card">
            <h4>藏品状态分布</h4>
            <div class="map-list">
              <div v-for="[k, v] in mapEntries(data.tokensByStatus)" :key="k" class="map-item">
                <span>{{ enumLabel('tokenStatus', k) }}</span>
                <b>{{ v }}</b>
              </div>
            </div>
          </div>
          <div class="map-card">
            <h4>订单类型分布</h4>
            <div class="map-list">
              <div v-for="[k, v] in mapEntries(data.ordersByType)" :key="k" class="map-item">
                <span>{{ enumLabel('orderType', k) }}</span>
                <b>{{ v }}</b>
              </div>
            </div>
          </div>
        </div>
      </template>
    </StateBlock>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { adminApi } from '../../api'
import StateBlock from '../../components/StateBlock.vue'
import { formatYuan } from '../../utils/money'
import { enumLabel } from '../../utils/format'
import { toErrorInfo } from '../../utils/error'

const loading = ref(true)
const data = ref(null)
const error = reactive({ message: '', code: '', status: 0 })

const totalTokens = computed(() => {
  if (!data.value || !data.value.tokensByStatus) return 0
  return Object.values(data.value.tokensByStatus).reduce((sum, n) => sum + Number(n || 0), 0)
})

function mapEntries(obj) {
  if (!obj) return []
  return Object.entries(obj)
}

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    data.value = await adminApi.stats()
  } catch (err) {
    const info = toErrorInfo(err)
    error.message = info.message
    error.code = info.code
    error.status = info.status
    data.value = null
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.tab-toolbar {
  margin-bottom: 12px;
}
.stat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.stat-card,
.money-card,
.map-card {
  border: 1px solid var(--border-soft);
  border-radius: 12px;
  padding: 14px;
  background: #fff;
}
.stat-label {
  color: var(--muted);
  font-size: 12px;
}
.stat-value {
  font-size: 24px;
  font-weight: 800;
  color: var(--text);
  margin-top: 4px;
}
.money-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.money-value {
  font-size: 22px;
  font-weight: 800;
  color: var(--primary);
  margin-top: 4px;
}
.maps-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 12px;
}
.map-card h4 {
  margin: 0 0 8px;
  font-size: 14px;
}
.map-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.map-item {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  color: #4b5563;
  padding: 4px 0;
  border-bottom: 1px dashed var(--border-soft);
}
.map-item:last-child {
  border-bottom: none;
}
</style>
