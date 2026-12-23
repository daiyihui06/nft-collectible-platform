<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">创作者中心</h1>
        <p class="page-subtitle">申请成为创作者、提交铸造、查看我的系列与销售记录</p>
      </div>
      <div v-if="auth.user" class="inline-actions">
        <StatusTag kind="creatorStatus" :value="auth.user.creatorStatus" />
        <StatusTag kind="kycStatus" :value="auth.user.kycStatus" />
      </div>
    </div>

    <section class="panel">
      <h3 class="section-title">创作者资格</h3>
      <StateBlock
        :loading="meLoading"
        :error="meError.message"
        :error-code="meError.code"
        :error-status="meError.status"
        loading-text="正在加载创作者状态…"
        @retry="init"
      >
        <template v-if="auth.user">
          <!-- 未申请 / 已驳回：申请表单 -->
          <template v-if="auth.user.creatorStatus === 'NONE' || auth.user.creatorStatus === 'REJECTED'">
            <el-alert
              v-if="auth.user.creatorStatus === 'REJECTED'"
              type="warning"
              :closable="false"
              show-icon
              title="上次创作者申请已被驳回，可重新填写理由提交申请"
              class="mb-12"
            />
            <el-alert
              v-if="applyError"
              type="error"
              :closable="false"
              show-icon
              class="mb-12"
              :title="applyError.status ? `申请失败（HTTP ${applyError.status}）` : '申请失败'"
            >
              <div class="error-detail">{{ applyError.message }}</div>
              <div v-if="applyError.code" class="error-meta">错误码：{{ applyError.code }}</div>
            </el-alert>
            <el-form label-position="top" class="apply-form" @submit.prevent="submitApply">
              <el-form-item label="申请理由（必填，最长 500 字）">
                <el-input
                  v-model="applyReason"
                  type="textarea"
                  :rows="4"
                  maxlength="500"
                  show-word-limit
                  placeholder="请说明创作方向、作品计划等"
                />
              </el-form-item>
              <el-button type="primary" :loading="applyBusy" :disabled="applyBusy" @click="submitApply">
                {{ applyBusy ? '提交中…' : '提交创作者申请' }}
              </el-button>
            </el-form>
          </template>

          <el-alert
            v-else-if="auth.user.creatorStatus === 'PENDING'"
            type="warning"
            :closable="false"
            show-icon
            title="创作者申请审核中，请等待管理员审核"
            description="审核通过后本页将显示铸造表单；审核结果会写入站内通知。"
          />

          <!-- 已通过：铸造表单 -->
          <template v-else-if="auth.user.creatorStatus === 'APPROVED'">
            <el-alert
              v-if="mintError"
              type="error"
              :closable="false"
              show-icon
              class="mb-12"
              :title="mintError.status ? `铸造失败（HTTP ${mintError.status}）` : '铸造失败'"
            >
              <div class="error-detail">{{ mintError.message }}</div>
              <div v-if="mintError.code" class="error-meta">错误码：{{ mintError.code }}</div>
              <div class="error-meta">
                铸造失败不会出现假成功；已上链的份数与系列状态以「我的系列」实时显示及后端错误说明为准。
              </div>
            </el-alert>
            <el-alert
              v-if="mintSuccess"
              type="success"
              :closable="false"
              show-icon
              class="mb-12"
              title="铸造成功，系列已提交待审核"
            >
              <div>
                系列 #{{ mintSuccess.id }}《{{ mintSuccess.name }}》，状态：{{ reviewStatusLabel(mintSuccess.reviewStatus) }}，
                共 {{ mintSuccess.tokens?.length || 0 }} 份。
              </div>
              <div class="error-meta">metadataHash：{{ mintSuccess.metadataHash || '—' }}</div>
            </el-alert>

            <el-form label-position="top" class="mint-form" @submit.prevent="submitMint">
              <div class="mint-grid">
                <el-form-item label="藏品图片（JPG / PNG / GIF / WEBP）" :error="mintErrors.image">
                  <input ref="fileInput" type="file" accept="image/*" class="file-input" @change="handleFileChange" />
                  <div class="form-tip">前端仅做类型与必填提示；图片格式/大小最终以后端校验为准（魔数识别，不信任扩展名）</div>
                  <div v-if="imagePreviewUrl" class="preview-wrap">
                    <img :src="imagePreviewUrl" alt="图片预览" class="preview-img" />
                    <div class="muted">已选择：{{ imageFile?.name }}</div>
                  </div>
                </el-form-item>

                <div class="mint-fields">
                  <el-form-item label="系列名称" :error="mintErrors.name">
                    <el-input v-model="mintForm.name" maxlength="100" placeholder="系列名称（最长 100 字）" />
                  </el-form-item>
                  <el-form-item label="分类" :error="mintErrors.category">
                    <el-input v-model="mintForm.category" maxlength="50" placeholder="如：数字艺术" />
                  </el-form-item>
                  <el-form-item label="系列介绍" :error="mintErrors.description">
                    <el-input
                      v-model="mintForm.description"
                      type="textarea"
                      :rows="3"
                      maxlength="1000"
                      show-word-limit
                      placeholder="作品介绍（最长 1000 字）"
                    />
                  </el-form-item>
                  <div class="three-cols">
                    <el-form-item label="价格（元 / 份）" :error="mintErrors.price">
                      <el-input v-model="mintForm.priceYuan" placeholder="如 100.00" />
                      <div class="form-tip">提交时换算为整数分；≤0 会被拒绝</div>
                    </el-form-item>
                    <el-form-item label="发行量（1–10 份）" :error="mintErrors.edition">
                      <el-input v-model="mintForm.editionCount" placeholder="1–10" />
                    </el-form-item>
                    <el-form-item label="版税比例（0–20%）" :error="mintErrors.royalty">
                      <el-input v-model="mintForm.royaltyPercent" placeholder="0–20" />
                    </el-form-item>
                  </div>
                </div>
              </div>
              <div class="inline-actions">
                <el-button type="primary" size="large" :loading="mintBusy" :disabled="mintBusy" @click="submitMint">
                  {{ mintBusy ? '图片上传 / 铸造上链中，请勿重复提交…' : '提交铸造' }}
                </el-button>
                <el-button :disabled="mintBusy" @click="resetMintForm">清空表单</el-button>
                <span v-if="mintBusy" class="form-tip">铸造需上传 IPFS 并逐份上链，可能较慢；期间禁止重复提交</span>
              </div>
            </el-form>
          </template>
        </template>
      </StateBlock>
    </section>

    <section class="panel">
      <div class="section-head-row">
        <h3 class="section-title">我的系列</h3>
        <el-button size="small" @click="loadSeries">刷新</el-button>
      </div>
      <StateBlock
        :loading="seriesLoading"
        :error="seriesError.message"
        :error-code="seriesError.code"
        :error-status="seriesError.status"
        :empty="!seriesLoading && !seriesError.message && seriesList.length === 0"
        empty-text="还没有铸造过系列"
        loading-text="正在加载我的系列…"
        @retry="loadSeries"
      >
        <div class="series-list">
          <div v-for="s in seriesList" :key="s.id" class="series-item">
            <div class="series-thumb">
              <CidImage :cid="s.imageCid" :alt="s.name" ratio="1 / 1" />
            </div>
            <div class="series-main">
              <div class="series-head">
                <div>
                  <span class="series-name">{{ s.name }}</span>
                  <span class="muted"> #{{ s.id }} · {{ s.category }}</span>
                </div>
                <StatusTag kind="reviewStatus" :value="s.reviewStatus" />
              </div>
              <div class="series-meta">
                <span>一口价 {{ formatYuan(s.priceCents) }}</span>
                <span>发行 {{ s.editionCount }} 份</span>
                <span>版税 {{ s.royaltyPercent }}%</span>
                <span>创建 {{ formatDateTime(s.createdAt) }}</span>
              </div>
              <div class="series-hash">
                元数据哈希：<CopyText :value="s.metadataHash" />
              </div>
              <div class="token-chips">
                <span class="muted">各份状态：</span>
                <span v-for="t in s.tokens || []" :key="t.id ?? t.tokenId" class="token-chip">
                  <span class="mono">#{{ displayValue(t.tokenId) }}</span>
                  <StatusTag kind="tokenStatus" :value="t.status" />
                </span>
                <span v-if="!s.tokens || s.tokens.length === 0" class="muted">暂无份数记录</span>
              </div>
            </div>
          </div>
        </div>
      </StateBlock>
    </section>

    <section class="panel">
      <div class="section-head-row">
        <h3 class="section-title">销售记录</h3>
        <el-button size="small" @click="loadSales">刷新</el-button>
      </div>
      <StateBlock
        :loading="salesLoading"
        :error="salesError.message"
        :error-code="salesError.code"
        :error-status="salesError.status"
        loading-text="正在加载销售记录…"
        @retry="loadSales"
      >
        <template v-if="salesData">
          <div class="income-bar">
            累计创作者收入：<span class="income-num">{{ formatYuan(salesData.totalIncomeCents) }}</span> 测试币
          </div>
          <el-table v-if="salesData.sales && salesData.sales.length" :data="salesData.sales" stripe>
            <el-table-column prop="orderId" label="订单号" width="90" />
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
              <template #default="{ row }">{{ row.buyerUsername || '—' }}</template>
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
            <el-table-column label="创作者所得" width="120">
              <template #default="{ row }">
                <span class="income-num">{{ formatYuan(row.creatorIncomeCents) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }"><StatusTag kind="orderStatus" :value="row.status" /></template>
            </el-table-column>
            <el-table-column label="时间" width="170">
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
          </el-table>
          <div v-else class="empty-inline">暂无销售记录</div>
        </template>
      </StateBlock>
    </section>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { creatorApi } from '../api'
import { auth } from '../stores/auth'
import StateBlock from '../components/StateBlock.vue'
import StatusTag from '../components/StatusTag.vue'
import CidImage from '../components/CidImage.vue'
import CopyText from '../components/CopyText.vue'
import { formatYuan, parseYuanToCents } from '../utils/money'
import { displayValue, formatDateTime, reviewStatusLabel } from '../utils/format'
import { toErrorInfo } from '../utils/error'

const meLoading = ref(true)
const meError = reactive({ message: '', code: '', status: 0 })

const applyReason = ref('')
const applyBusy = ref(false)
const applyError = ref(null)

const seriesLoading = ref(true)
const seriesError = reactive({ message: '', code: '', status: 0 })
const seriesList = ref([])

const salesLoading = ref(true)
const salesError = reactive({ message: '', code: '', status: 0 })
const salesData = ref(null)

const fileInput = ref(null)
const imageFile = ref(null)
const imagePreviewUrl = ref('')
const mintBusy = ref(false)
const mintError = ref(null)
const mintSuccess = ref(null)
const mintForm = reactive({
  name: '',
  category: '',
  description: '',
  priceYuan: '',
  editionCount: '',
  royaltyPercent: ''
})
const mintErrors = reactive({
  image: '',
  name: '',
  category: '',
  description: '',
  price: '',
  edition: '',
  royalty: ''
})

function clearMintErrors() {
  Object.keys(mintErrors).forEach((k) => {
    mintErrors[k] = ''
  })
}

function revokePreview() {
  if (imagePreviewUrl.value) {
    URL.revokeObjectURL(imagePreviewUrl.value)
    imagePreviewUrl.value = ''
  }
}

function handleFileChange(event) {
  mintErrors.image = ''
  const file = event.target.files && event.target.files[0]
  revokePreview()
  if (!file) {
    imageFile.value = null
    return
  }
  if (!file.type || !file.type.startsWith('image/')) {
    imageFile.value = null
    mintErrors.image = '请选择图片文件（JPG / PNG / GIF / WEBP）'
    event.target.value = ''
    return
  }
  imageFile.value = file
  imagePreviewUrl.value = URL.createObjectURL(file)
}

function resetMintForm() {
  mintForm.name = ''
  mintForm.category = ''
  mintForm.description = ''
  mintForm.priceYuan = ''
  mintForm.editionCount = ''
  mintForm.royaltyPercent = ''
  imageFile.value = null
  if (fileInput.value) fileInput.value.value = ''
  revokePreview()
  clearMintErrors()
}

async function loadMe() {
  meLoading.value = true
  meError.message = ''
  meError.code = ''
  meError.status = 0
  try {
    await auth.fetchMe()
  } catch (err) {
    const info = toErrorInfo(err)
    meError.message = info.message
    meError.code = info.code
    meError.status = info.status
  } finally {
    meLoading.value = false
  }
}

async function loadSeries() {
  seriesLoading.value = true
  seriesError.message = ''
  seriesError.code = ''
  seriesError.status = 0
  try {
    const res = await creatorApi.series()
    seriesList.value = Array.isArray(res) ? res : []
  } catch (err) {
    const info = toErrorInfo(err)
    seriesError.message = info.message
    seriesError.code = info.code
    seriesError.status = info.status
    seriesList.value = []
  } finally {
    seriesLoading.value = false
  }
}

async function loadSales() {
  salesLoading.value = true
  salesError.message = ''
  salesError.code = ''
  salesError.status = 0
  try {
    salesData.value = await creatorApi.sales()
  } catch (err) {
    const info = toErrorInfo(err)
    salesError.message = info.message
    salesError.code = info.code
    salesError.status = info.status
    salesData.value = null
  } finally {
    salesLoading.value = false
  }
}

async function init() {
  await loadMe()
  loadSeries()
  loadSales()
}

async function submitApply() {
  if (applyBusy.value) return
  const reason = applyReason.value.trim()
  if (!reason) {
    applyError.value = { message: '申请理由不能为空', code: '', status: 0 }
    return
  }
  if (reason.length > 500) {
    applyError.value = { message: '申请理由最长 500 个字符', code: '', status: 0 }
    return
  }
  try {
    await ElMessageBox.confirm('确认提交创作者申请？提交后需等待管理员审核。', '确认申请', {
      confirmButtonText: '确认提交',
      cancelButtonText: '取消',
      type: 'info'
    })
  } catch (e) {
    return
  }
  if (applyBusy.value) return
  applyBusy.value = true
  applyError.value = null
  try {
    const res = await creatorApi.apply({ reason })
    ElMessage.success(`申请已提交，状态：${res.status}`)
    applyReason.value = ''
    await auth.refreshMe()
  } catch (err) {
    const info = toErrorInfo(err)
    applyError.value = info
    ElMessage.error(info.message)
  } finally {
    applyBusy.value = false
  }
}

function validateMintForm() {
  clearMintErrors()
  let firstError = ''
  const setErr = (key, msg) => {
    mintErrors[key] = msg
    if (!firstError) firstError = msg
  }

  if (!imageFile.value) setErr('image', '请上传藏品图片')
  if (!mintForm.name.trim()) setErr('name', '请填写系列名称')
  else if (mintForm.name.trim().length > 100) setErr('name', '系列名称最长 100 个字符')
  if (!mintForm.category.trim()) setErr('category', '请填写分类')
  else if (mintForm.category.trim().length > 50) setErr('category', '分类最长 50 个字符')
  if (!mintForm.description.trim()) setErr('description', '请填写系列介绍')
  else if (mintForm.description.trim().length > 1000) setErr('description', '系列介绍最长 1000 个字符')

  const parsedPrice = parseYuanToCents(mintForm.priceYuan)
  if (!parsedPrice.ok) setErr('price', parsedPrice.error)
  else if (parsedPrice.cents <= 0) setErr('price', '价格必须大于 0（单位：分）')

  const editionRaw = String(mintForm.editionCount ?? '').trim()
  if (!/^\d+$/.test(editionRaw)) {
    setErr('edition', '发行量必须为 1–10 的整数')
  } else {
    const edition = Number(editionRaw)
    if (!Number.isInteger(edition) || edition < 1 || edition > 10) {
      setErr('edition', '发行量必须为 1–10 的整数（前端已拦截，后端还会再校验）')
    }
  }

  const royaltyRaw = String(mintForm.royaltyPercent ?? '').trim()
  if (!/^\d+$/.test(royaltyRaw)) {
    setErr('royalty', '版税比例必须为 0–20 的整数')
  } else {
    const royalty = Number(royaltyRaw)
    if (!Number.isInteger(royalty) || royalty < 0 || royalty > 20) {
      setErr('royalty', '版税比例必须为 0–20 的整数（前端已拦截，后端还会再校验）')
    }
  }

  return { ok: !firstError, firstError, priceCents: parsedPrice.ok ? parsedPrice.cents : null }
}

async function submitMint() {
  if (mintBusy.value) return
  const check = validateMintForm()
  if (!check.ok) {
    ElMessage.warning(check.firstError)
    return
  }
  mintBusy.value = true
  mintError.value = null
  mintSuccess.value = null
  try {
    const formData = new FormData()
    formData.append('image', imageFile.value)
    formData.append('name', mintForm.name.trim())
    formData.append('category', mintForm.category.trim())
    formData.append('description', mintForm.description.trim())
    formData.append('priceCents', String(check.priceCents))
    formData.append('editionCount', String(Number(String(mintForm.editionCount).trim())))
    formData.append('royaltyPercent', String(Number(String(mintForm.royaltyPercent).trim())))
    const res = await creatorApi.mint(formData)
    mintSuccess.value = res
    ElMessage.success('铸造请求成功，系列已提交待审核')
    resetMintForm()
    auth.refreshMe()
    loadSeries()
    loadSales()
  } catch (err) {
    const info = toErrorInfo(err)
    mintError.value = info
    ElMessage.error(info.message)
  } finally {
    mintBusy.value = false
  }
}

onMounted(init)
onBeforeUnmount(revokePreview)
</script>

<style scoped>
.mb-12 {
  margin-bottom: 12px;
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
.apply-form {
  max-width: 620px;
}
.mint-grid {
  display: grid;
  grid-template-columns: 280px 1fr;
  gap: 20px;
}
.file-input {
  width: 100%;
}
.preview-wrap {
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.preview-img {
  width: 180px;
  height: 180px;
  object-fit: cover;
  border-radius: 12px;
  border: 1px solid var(--border);
}
.three-cols {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}
.series-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.series-item {
  display: flex;
  gap: 14px;
  border: 1px solid var(--border-soft);
  border-radius: 12px;
  padding: 12px;
  background: #fff;
}
.series-thumb {
  width: 92px;
  height: 92px;
  flex: none;
  border-radius: 10px;
  overflow: hidden;
  border: 1px solid var(--border-soft);
}
.series-main {
  flex: 1;
  min-width: 0;
}
.series-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.series-name {
  font-weight: 700;
  font-size: 15px;
}
.series-meta {
  display: flex;
  gap: 14px;
  flex-wrap: wrap;
  color: var(--muted);
  font-size: 12px;
  margin: 6px 0;
}
.series-hash {
  font-size: 12px;
  color: var(--muted);
  margin-bottom: 6px;
}
.token-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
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
.income-bar {
  margin-bottom: 12px;
  font-size: 13px;
}
.income-num {
  font-weight: 700;
  color: var(--primary);
}
@media (max-width: 760px) {
  .mint-grid {
    grid-template-columns: 1fr;
  }
  .three-cols {
    grid-template-columns: 1fr;
  }
}
</style>
