<template>
  <div class="tab-pane">
    <div class="toolbar tab-toolbar">
      <el-select v-model="statusFilter" style="width: 170px" @change="handleSearch">
        <el-option label="全部状态" value="" />
        <el-option label="待审核 PENDING" value="PENDING" />
        <el-option label="已通过 APPROVED" value="APPROVED" />
        <el-option label="已驳回 REJECTED" value="REJECTED" />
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
      empty-text="暂无创作者申请"
      loading-text="正在加载创作者申请…"
      @retry="load"
    >
      <el-table :data="rows" stripe>
        <el-table-column prop="id" label="申请 ID" width="90" />
        <el-table-column label="申请人" min-width="150">
          <template #default="{ row }">
            <div>{{ row.username }}（{{ row.nickname }}）</div>
            <div class="muted">用户 ID：{{ row.userId }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="申请理由" min-width="220" show-overflow-tooltip />
        <el-table-column label="状态" width="110">
          <template #default="{ row }"><StatusTag kind="applicationStatus" :value="row.status" /></template>
        </el-table-column>
        <el-table-column label="申请时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="审核时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.reviewedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <div v-if="row.status === 'PENDING'" class="inline-actions">
              <el-button
                type="success"
                size="small"
                :loading="busyId === row.id && busyKind === 'approve'"
                :disabled="busyId === row.id"
                @click="approve(row)"
              >
                通过
              </el-button>
              <el-button
                type="danger"
                size="small"
                :loading="busyId === row.id && busyKind === 'reject'"
                :disabled="busyId === row.id"
                @click="reject(row)"
              >
                驳回
              </el-button>
            </div>
            <span v-else class="muted">已审核</span>
          </template>
        </el-table-column>
      </el-table>
    </StateBlock>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../../api'
import StateBlock from '../../components/StateBlock.vue'
import StatusTag from '../../components/StatusTag.vue'
import { formatDateTime } from '../../utils/format'
import { toErrorInfo } from '../../utils/error'

const statusFilter = ref('')
const loading = ref(true)
const rows = ref([])
const error = reactive({ message: '', code: '', status: 0 })
const actionError = ref(null)
const busyId = ref(null)
const busyKind = ref('')

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    const params = statusFilter.value ? { status: statusFilter.value } : {}
    const res = await adminApi.creatorApplications(params)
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

function handleSearch() {
  load()
}

async function doReview(row, approved, reason, kind) {
  if (busyId.value) return
  busyId.value = row.id
  busyKind.value = kind
  actionError.value = null
  try {
    const payload = { applicationId: row.id, approved }
    if (reason) payload.reason = reason
    const res = await adminApi.reviewCreatorApplication(payload)
    ElMessage.success(`已${approved ? '通过' : '驳回'}申请，当前状态：${res.status}`)
    await load()
  } catch (err) {
    const info = toErrorInfo(err)
    actionError.value = info
    ElMessage.error(info.message)
  } finally {
    busyId.value = null
    busyKind.value = ''
  }
}

async function approve(row) {
  try {
    await ElMessageBox.confirm(`确认通过用户「${row.username}」的创作者申请？通过后其可铸造藏品。`, '确认通过', {
      confirmButtonText: '确认通过',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch (e) {
    return
  }
  await doReview(row, true, '', 'approve')
}

async function reject(row) {
  let reason
  try {
    const res = await ElMessageBox.prompt(`请填写驳回用户「${row.username}」创作者申请的原因`, '驳回申请', {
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
  await doReview(row, false, reason, 'reject')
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
</style>
