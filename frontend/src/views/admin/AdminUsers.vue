<template>
  <div class="tab-pane">
    <div class="toolbar tab-toolbar">
      <el-input
        v-model="keyword"
        placeholder="按用户名 / 昵称搜索"
        clearable
        style="width: 240px"
        @keyup.enter="handleSearch"
      />
      <el-button type="primary" @click="handleSearch">搜索</el-button>
      <el-button @click="handleReset">重置</el-button>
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
      :empty="!loading && !error.message && pageData.content.length === 0"
      empty-text="没有符合条件的用户"
      loading-text="正在加载用户列表…"
      @retry="load"
    >
      <el-table :data="pageData.content" stripe>
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="账号 / 昵称" min-width="150">
          <template #default="{ row }">
            <div>{{ row.username }}</div>
            <div class="muted">{{ row.nickname }}</div>
          </template>
        </el-table-column>
        <el-table-column label="角色" width="100">
          <template #default="{ row }"><StatusTag kind="role" :value="row.role" /></template>
        </el-table-column>
        <el-table-column label="创作者状态" width="120">
          <template #default="{ row }"><StatusTag kind="creatorStatus" :value="row.creatorStatus" /></template>
        </el-table-column>
        <el-table-column label="实名状态" width="130">
          <template #default="{ row }"><StatusTag kind="kycStatus" :value="row.kycStatus" /></template>
        </el-table-column>
        <el-table-column label="余额" width="130">
          <template #default="{ row }">{{ formatYuan(row.balanceCents) }}</template>
        </el-table-column>
        <el-table-column label="链上地址" min-width="190">
          <template #default="{ row }"><CopyText :value="row.chainAddress" /></template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.disabled ? 'danger' : 'success'" size="small">
              {{ row.disabled ? '已禁用' : '正常' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="注册时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button
              :type="row.disabled ? 'success' : 'danger'"
              size="small"
              :loading="busyId === row.id"
              :disabled="busyId === row.id"
              @click="toggleDisabled(row)"
            >
              {{ row.disabled ? '启用' : '禁用' }}
            </el-button>
          </template>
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
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../../api'
import StateBlock from '../../components/StateBlock.vue'
import StatusTag from '../../components/StatusTag.vue'
import CopyText from '../../components/CopyText.vue'
import { formatYuan } from '../../utils/money'
import { formatDateTime } from '../../utils/format'
import { toErrorInfo } from '../../utils/error'

const keyword = ref('')
const page = ref(0)
const size = 10
const loading = ref(true)
const error = reactive({ message: '', code: '', status: 0 })
const pageData = ref({ content: [], page: 0, size, totalElements: 0, totalPages: 0 })
const actionError = ref(null)
const busyId = ref(null)

async function load() {
  loading.value = true
  error.message = ''
  error.code = ''
  error.status = 0
  try {
    const params = { page: page.value, size }
    if (keyword.value.trim()) params.keyword = keyword.value.trim()
    const res = await adminApi.users(params)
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

function handleReset() {
  keyword.value = ''
  page.value = 0
  load()
}

async function toggleDisabled(row) {
  if (busyId.value) return
  const nextDisabled = !row.disabled
  const actionText = nextDisabled ? '禁用' : '启用'
  const tip = nextDisabled
    ? `确认禁用用户「${row.username}（${row.nickname}）」？禁用后其无法登录，已签发令牌立即失效且不能交易。`
    : `确认启用用户「${row.username}（${row.nickname}）」？`
  try {
    await ElMessageBox.confirm(tip, `确认${actionText}用户`, {
      confirmButtonText: `确认${actionText}`,
      cancelButtonText: '取消',
      type: nextDisabled ? 'warning' : 'info'
    })
  } catch (e) {
    return
  }
  if (busyId.value) return
  busyId.value = row.id
  actionError.value = null
  try {
    const res = await adminApi.disableUser(row.id, { disabled: nextDisabled })
    ElMessage.success(`已${actionText}用户「${res.username}」，当前状态：${res.disabled ? '已禁用' : '正常'}`)
    await load()
  } catch (err) {
    const info = toErrorInfo(err)
    actionError.value = info
    ElMessage.error(info.message)
  } finally {
    busyId.value = null
  }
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
