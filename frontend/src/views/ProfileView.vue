<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">个人中心</h1>
        <p class="page-subtitle">账号信息、实名认证与站内通知</p>
      </div>
      <el-button @click="loadUser">刷新账号</el-button>
    </div>

    <section class="panel">
      <h3 class="section-title">账号信息</h3>
      <StateBlock
        :loading="userLoading"
        :error="userError.message"
        :error-code="userError.code"
        :error-status="userError.status"
        loading-text="正在加载账号信息…"
        @retry="loadUser"
      >
        <template v-if="user">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="用户名">{{ user.username }}</el-descriptions-item>
            <el-descriptions-item label="昵称">{{ user.nickname }}</el-descriptions-item>
            <el-descriptions-item label="角色">
              <StatusTag kind="role" :value="user.role" />
            </el-descriptions-item>
            <el-descriptions-item label="账号状态">
              <el-tag :type="user.disabled ? 'danger' : 'success'" size="small">
                {{ user.disabled ? '已禁用' : '正常' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="创作者状态">
              <StatusTag kind="creatorStatus" :value="user.creatorStatus" />
            </el-descriptions-item>
            <el-descriptions-item label="实名状态">
              <StatusTag kind="kycStatus" :value="user.kycStatus" />
            </el-descriptions-item>
            <el-descriptions-item label="实名姓名">{{ displayValue(user.kycName) }}</el-descriptions-item>
            <el-descriptions-item label="账户余额">
              <span class="balance">{{ formatYuan(user.balanceCents) }} 测试币</span>
            </el-descriptions-item>
            <el-descriptions-item label="链上地址（托管钱包）" :span="2">
              <CopyText :value="user.chainAddress" />
            </el-descriptions-item>
            <el-descriptions-item label="用户 ID">{{ user.id }}</el-descriptions-item>
            <el-descriptions-item label="注册时间">{{ formatDateTime(user.createdAt) }}</el-descriptions-item>
          </el-descriptions>
        </template>
      </StateBlock>
    </section>

    <section class="panel">
      <h3 class="section-title">实名认证</h3>
      <div v-if="user">
        <el-alert
          v-if="user.kycStatus === 'APPROVED'"
          type="success"
          :closable="false"
          show-icon
          title="已完成实名认证，可进行购买与抽取盲盒"
          :description="`实名姓名：${user.kycName || '—'}`"
        />
        <el-alert
          v-else-if="user.kycStatus === 'PENDING'"
          type="warning"
          :closable="false"
          show-icon
          title="实名申请审核中，请等待管理员审核"
          description="审核结果将写入站内通知，通过后即可购买与抽取盲盒。"
        />
        <template v-else>
          <el-alert
            v-if="user.kycStatus === 'REJECTED'"
            type="warning"
            :closable="false"
            show-icon
            title="上次实名申请已被驳回，可修改后重新提交"
            class="kyc-alert"
          />
          <el-alert
            v-if="kycError"
            type="error"
            :closable="false"
            show-icon
            class="kyc-alert"
            :title="kycError.status ? `提交失败（HTTP ${kycError.status}）` : '提交失败'"
          >
            <div class="error-detail">{{ kycError.message }}</div>
            <div v-if="kycError.code" class="error-meta">错误码：{{ kycError.code }}</div>
          </el-alert>
          <el-form label-position="top" class="kyc-form" @submit.prevent="submitKyc">
            <el-form-item label="真实姓名">
              <el-input v-model="realName" placeholder="请输入真实姓名（最长 50 个字符）" maxlength="50" />
              <div class="form-tip">提交后进入待审核，由管理员审核通过后完成实名认证</div>
            </el-form-item>
            <el-button type="primary" :loading="kycBusy" :disabled="kycBusy" @click="submitKyc">
              {{ kycBusy ? '提交中…' : '提交实名申请' }}
            </el-button>
          </el-form>
        </template>
      </div>
      <div v-else class="empty-inline">账号信息加载后可提交实名申请</div>
    </section>

    <section class="panel">
      <div class="section-head-row">
        <h3 class="section-title">站内通知</h3>
        <div class="inline-actions">
          <el-tag v-if="notices.length" type="danger" effect="plain" size="small">
            未读 {{ unreadCount }} 条
          </el-tag>
          <el-button
            size="small"
            :loading="readAllBusy"
            :disabled="readAllBusy || unreadCount === 0"
            @click="markAllRead"
          >
            {{ readAllBusy ? '标记中…' : '全部已读' }}
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="noticeActionError"
        type="error"
        :closable="false"
        show-icon
        class="kyc-alert"
        title="操作失败"
      >
        <div class="error-detail">{{ noticeActionError }}</div>
      </el-alert>

      <StateBlock
        :loading="noticeLoading"
        :error="noticeError.message"
        :error-code="noticeError.code"
        :error-status="noticeError.status"
        :empty="!noticeLoading && !noticeError.message && notices.length === 0"
        empty-text="暂无通知"
        loading-text="正在加载通知…"
        @retry="loadNotices"
      >
        <div class="notice-list">
          <div
            v-for="item in notices"
            :key="item.id"
            class="notice-item"
            :class="{ unread: !item.read }"
          >
            <div class="notice-title">
              <span>
                <span v-if="!item.read" class="unread-dot"></span>
                {{ item.title }}
                <el-tag v-if="!item.read" type="danger" size="small" effect="plain">未读</el-tag>
              </span>
              <span class="notice-time">{{ formatDateTime(item.createdAt) }}</span>
            </div>
            <div class="notice-content">{{ item.content }}</div>
          </div>
        </div>
      </StateBlock>
    </section>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { authApi } from '../api'
import { auth } from '../stores/auth'
import StateBlock from '../components/StateBlock.vue'
import StatusTag from '../components/StatusTag.vue'
import CopyText from '../components/CopyText.vue'
import { formatYuan } from '../utils/money'
import { displayValue, formatDateTime } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const user = ref(null)
const userLoading = ref(true)
const userError = reactive({ message: '', code: '', status: 0 })

const realName = ref('')
const kycBusy = ref(false)
const kycError = ref(null)

const notices = ref([])
const noticeLoading = ref(true)
const noticeError = reactive({ message: '', code: '', status: 0 })
const readAllBusy = ref(false)
const noticeActionError = ref('')

const unreadCount = computed(() => notices.value.filter((n) => !n.read).length)

async function loadUser() {
  userLoading.value = true
  userError.message = ''
  userError.code = ''
  userError.status = 0
  try {
    user.value = await auth.fetchMe()
  } catch (err) {
    const info = toErrorInfo(err)
    user.value = null
    userError.message = info.message
    userError.code = info.code
    userError.status = info.status
  } finally {
    userLoading.value = false
  }
}

async function submitKyc() {
  if (kycBusy.value) return
  const name = realName.value.trim()
  if (!name) {
    kycError.value = { message: '请输入真实姓名', code: '', status: 0 }
    return
  }
  if (name.length > 50) {
    kycError.value = { message: '姓名最长 50 个字符', code: '', status: 0 }
    return
  }
  try {
    await ElMessageBox.confirm(`确认提交实名信息，真实姓名：「${name}」？`, '确认提交实名申请', {
      confirmButtonText: '确认提交',
      cancelButtonText: '取消',
      type: 'info'
    })
  } catch (e) {
    return
  }
  if (kycBusy.value) return
  kycBusy.value = true
  kycError.value = null
  try {
    const res = await authApi.submitKyc({ realName: name })
    user.value = res
    auth.refreshMe()
    realName.value = ''
    ElMessage.success('实名申请已提交，等待管理员审核')
  } catch (err) {
    const info = toErrorInfo(err)
    kycError.value = info
    ElMessage.error(info.message)
  } finally {
    kycBusy.value = false
  }
}

async function loadNotices() {
  noticeLoading.value = true
  noticeError.message = ''
  noticeError.code = ''
  noticeError.status = 0
  try {
    const res = await authApi.notifications()
    notices.value = Array.isArray(res) ? res : []
  } catch (err) {
    const info = toErrorInfo(err)
    notices.value = []
    noticeError.message = info.message
    noticeError.code = info.code
    noticeError.status = info.status
  } finally {
    noticeLoading.value = false
  }
}

async function markAllRead() {
  if (readAllBusy.value || unreadCount.value === 0) return
  readAllBusy.value = true
  noticeActionError.value = ''
  try {
    const res = await authApi.readAllNotifications()
    ElMessage.success(`已标记 ${res.updated ?? 0} 条通知为已读`)
    await loadNotices()
  } catch (err) {
    const info = toErrorInfo(err)
    noticeActionError.value = `${info.message}${info.code ? `（${info.code}）` : ''}`
    ElMessage.error(info.message)
  } finally {
    readAllBusy.value = false
  }
}

onMounted(() => {
  loadUser()
  loadNotices()
})
</script>

<style scoped>
.balance {
  font-weight: 800;
  color: var(--primary);
  font-size: 16px;
}
.kyc-alert {
  margin-bottom: 12px;
}
.kyc-form {
  max-width: 460px;
}
.section-head-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.section-head-row .section-title {
  margin-bottom: 12px;
}
</style>
