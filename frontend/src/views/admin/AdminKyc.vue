<template>
  <div class="tab-pane">
    <div class="toolbar tab-toolbar">
      <el-select v-model="statusFilter" style="width: 180px" @change="load">
        <el-option label="全部状态" value="" />
        <el-option label="待审核 PENDING" value="PENDING" />
        <el-option label="已通过 APPROVED" value="APPROVED" />
        <el-option label="已驳回 REJECTED" value="REJECTED" />
        <el-option label="未提交 NONE" value="NONE" />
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
      empty-text="暂无实名申请记录"
      loading-text="正在加载实名申请…"
      @retry="load"
    >
      <el-table :data="rows" stripe>
        <el-table-column prop="id" label="用户 ID" width="90" />
        <el-table-column label="账号" min-width="150">
          <template #default="{ row }">
            <div>{{ row.username }}</div>
            <div class="muted">{{ row.nickname }}</div>
          </template>
        </el-table-column>
        <el-table-column label="实名姓名" min-width="120">
          <template #default="{ row }">{{ row.kycName || '—' }}</template>
        </el-table-column>
        <el-table-column label="实名状态" width="130">
          <template #default="{ row }"><StatusTag kind="kycStatus" :value="row.kycStatus" /></template>
        </el-table-column>
        <el-table-column label="角色" width="110">
          <template #default="{ row }"><StatusTag kind="role" :value="row.role" /></template>
        </el-table-column>
        <el-table-column label="注册时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <div v-if="row.kycStatus === 'PENDING'" class="inline-actions">
              <el-button
                type="success"
                size="small"
                :loading="busyKey === `${row.id}-approve`"
                :disabled="!!busyKey"
                @click="approve(row)"
              >
                通过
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
            <span v-else class="muted">—</span>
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
const busyKey = ref('')

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    const params = statusFilter.value ? { status: statusFilter.value } : {}
    const res = await adminApi.kycList(params)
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
    const payload = { userId: row.id, approved }
    if (reason) payload.reason = reason
    const res = await adminApi.reviewKyc(payload)
    ElMessage.success(`已${approved ? '通过' : '驳回'}实名申请，当前实名状态：${res.kycStatus}`)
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
      `确认通过用户「${row.username}」的实名申请（姓名：${row.kycName || '—'}）？通过后可进行购买与抽取盲盒。`,
      '确认通过实名',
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
    const res = await ElMessageBox.prompt(`请填写驳回用户「${row.username}」实名申请的原因`, '驳回实名', {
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
</style>
