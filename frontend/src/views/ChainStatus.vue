<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">链状态</h1>
        <p class="page-subtitle">每 5 秒自动刷新一次，实时读取联盟链节点数据，不展示历史缓存</p>
      </div>
      <div class="inline-actions">
        <span v-if="lastUpdated" class="muted">最后成功更新：{{ lastUpdatedText }}</span>
        <el-button :loading="loading" @click="manualLoad">立即刷新</el-button>
      </div>
    </div>

    <StateBlock
      :loading="loading"
      :error="error.message"
      :error-code="error.code"
      :error-status="error.status"
      error-title="链状态获取失败"
      loading-text="正在查询链状态…"
      @retry="manualLoad"
    >
      <template v-if="data">
        <el-alert
          type="success"
          :closable="false"
          show-icon
          title="链连接正常，以下为实时数据"
          class="chain-ok"
        />
        <div class="stat-grid">
          <div class="stat-card">
            <div class="stat-label">区块高度 blockNumber</div>
            <div class="stat-num">{{ data.blockNumber }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">共识节点数 nodeCount</div>
            <div class="stat-num">{{ data.nodeCount }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">藏品总发行 totalSupply</div>
            <div class="stat-num">{{ data.totalSupply }}</div>
          </div>
          <div class="stat-card">
            <div class="stat-label">群组 groupId</div>
            <div class="stat-num small">{{ displayValue(data.groupId) }}</div>
          </div>
        </div>

        <section class="panel">
          <h3 class="section-title">合约地址 contractAddress</h3>
          <CopyText :value="data.contractAddress" />
          <p class="form-tip">合约地址来自平台配置；totalSupply 与区块高度均为实时查询合约与节点的结果。</p>
        </section>
      </template>
    </StateBlock>

    <div v-if="error.message" class="muted refresh-note">
      自动刷新每 5 秒执行一次；接口失败时不显示旧数据，恢复后会自动重新展示实时状态。
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { chainApi } from '../api'
import StateBlock from '../components/StateBlock.vue'
import CopyText from '../components/CopyText.vue'
import { displayValue } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const loading = ref(true)
const data = ref(null)
const error = reactive({ message: '', code: '', status: 0 })
const lastUpdated = ref(null)
let timer = null
let inFlight = false

const lastUpdatedText = computed(() => {
  if (!lastUpdated.value) return ''
  return lastUpdated.value.toLocaleTimeString('zh-CN', { hour12: false })
})

async function load(manual = false) {
  if (inFlight) return
  inFlight = true
  if (manual || !data.value) loading.value = true
  try {
    const res = await chainApi.status()
    data.value = res
    lastUpdated.value = new Date()
    error.message = ''
    error.code = ''
    error.status = 0
  } catch (err) {
    const info = toErrorInfo(err)
    // 失败时清空旧数据，避免把过期数据冒充实时链状态
    data.value = null
    error.message = info.message
    error.code = info.code
    error.status = info.status
  } finally {
    loading.value = false
    inFlight = false
  }
}

function manualLoad() {
  load(true)
}

onMounted(() => {
  load(true)
  timer = setInterval(() => load(false), 5000)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
  timer = null
})
</script>

<style scoped>
.chain-ok {
  margin-bottom: 14px;
  border-radius: 10px;
}
.stat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}
.stat-card {
  background: var(--surface);
  border: 1px solid var(--border-soft);
  border-radius: 14px;
  padding: 18px;
  box-shadow: 0 2px 10px rgba(31, 36, 48, 0.03);
}
.stat-label {
  color: var(--muted);
  font-size: 12px;
}
.stat-num {
  font-size: 28px;
  font-weight: 800;
  color: var(--primary);
  margin-top: 4px;
  word-break: break-all;
}
.stat-num.small {
  font-size: 20px;
}
.refresh-note {
  font-size: 12px;
}
</style>
