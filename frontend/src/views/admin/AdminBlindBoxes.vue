<template>
  <div class="tab-pane">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="mb-12"
      title="接口说明：后端没有管理端 DRAFT 盲盒列表接口，DRAFT 活动也不会出现在公开列表（GET /api/blind-boxes 仅返回 ACTIVE/ENDED）"
      description="本页保留刚创建 / 刚操作接口返回的草稿信息，刷新页面后可手动输入活动 ID 继续入池或激活；不会伪造活动列表或数据。"
    />

    <section class="sub-panel">
      <h4 class="sub-title">1. 新建盲盒活动（初始状态 DRAFT）</h4>
      <div class="create-row">
        <el-input v-model="boxName" placeholder="盲盒名称（最长 100 字）" maxlength="100" style="width: 240px" />
        <el-input v-model="boxPriceYuan" placeholder="抽取价（元），如 50.00" style="width: 200px" />
        <el-button type="primary" :loading="createBusy" :disabled="createBusy" @click="submitCreate">
          {{ createBusy ? '创建中…' : '创建活动' }}
        </el-button>
      </div>
      <div class="form-tip">价格按元输入，提交时精确换算为整数分（priceCents），必须大于 0</div>
      <el-alert
        v-if="createError"
        type="error"
        show-icon
        class="mt-10"
        :title="createError.status ? `创建失败（HTTP ${createError.status}）` : '创建失败'"
        @close="createError = null"
      >
        <div class="error-detail">{{ createError.message }}</div>
        <div v-if="createError.code" class="error-meta">错误码：{{ createError.code }}</div>
      </el-alert>
    </section>

    <section class="sub-panel">
      <h4 class="sub-title">2. 当前草稿活动</h4>
      <div class="toolbar">
        <el-input v-model="targetBoxId" placeholder="活动 ID（创建后自动填入）" style="width: 220px" />
        <span class="muted">入池与激活的目标活动 ID</span>
      </div>
      <div v-if="draftBox" class="draft-card mt-10">
        <div class="inline-actions">
          <b>#{{ draftBox.id }} {{ draftBox.name || '（来自活动 ID）' }}</b>
          <StatusTag kind="boxStatus" :value="draftBox.status" />
          <span v-if="draftBox.priceCents !== undefined">抽取价 {{ formatYuan(draftBox.priceCents) }}</span>
          <span v-if="draftBox.totalItems !== undefined">共 {{ draftBox.totalItems }} 件 / 剩余 {{ draftBox.remainingItems }} 件</span>
        </div>
        <div v-if="draftBox.items && draftBox.items.length" class="draft-items mt-10">
          <span class="muted">已入池明细：</span>
          <span v-for="it in draftBox.items" :key="`${it.tokenId}-${it.status}`" class="item-chip">
            <span class="mono">#{{ it.tokenId }}</span>
            <StatusTag kind="rarity" :value="it.rarity" />
            <StatusTag kind="boxItemStatus" :value="it.status" />
          </span>
        </div>
        <div v-if="draftBox.pool && draftBox.pool.length" class="draft-pool mt-10">
          <span v-for="p in draftBox.pool" :key="p.rarity" class="item-chip">
            {{ rarityLabel(p.rarity) }}：总 {{ p.total }} / 剩余 {{ p.remaining }}
          </span>
        </div>
      </div>
      <div v-else class="muted mt-10">尚未创建或操作草稿活动；如果已知草稿活动 ID，可在上方输入。</div>
    </section>

    <section class="sub-panel">
      <div class="sub-head">
        <h4 class="sub-title">3. 从在售藏品中选择入池并标稀有度</h4>
        <el-button :loading="loadingCandidates" :disabled="loadingCandidates" @click="loadCandidates">
          {{ loadingCandidates ? '加载中…' : '加载可入池藏品（ON_SALE）' }}
        </el-button>
      </div>
      <div class="form-tip">
        通过集市公开接口遍历已审核系列详情，筛选状态为 ON_SALE 的份；不调用不存在的管理端藏品列表接口。
        已入池的藏品状态会变为 IN_BLIND_BOX，不会再次出现在可选列表中。已选 {{ selectedCount }} 件（单次最多 50 件）。
      </div>

      <el-alert
        v-if="candidatesError"
        type="error"
        show-icon
        class="mt-10"
        title="加载可入池藏品失败"
        @close="candidatesError = null"
      >
        <div class="error-detail">{{ candidatesError.message }}</div>
        <div v-if="candidatesError.code" class="error-meta">错误码：{{ candidatesError.code }}</div>
        <el-button size="small" type="primary" class="mt-10" @click="loadCandidates">重试</el-button>
      </el-alert>
      <el-alert
        v-if="candidatesWarning"
        type="warning"
        show-icon
        class="mt-10"
        title="部分系列详情加载失败（已跳过，以下列表可能不完整）"
        @close="candidatesWarning = ''"
      >
        <div class="error-detail">{{ candidatesWarning }}</div>
      </el-alert>

      <el-table v-if="candidates.length" :data="candidates" stripe max-height="340" class="mt-10">
        <el-table-column label="选择" width="64">
          <template #default="{ row }">
            <el-checkbox v-model="row.selected" />
          </template>
        </el-table-column>
        <el-table-column label="tokenId" width="120">
          <template #default="{ row }"><span class="mono">#{{ row.tokenId }}</span></template>
        </el-table-column>
        <el-table-column prop="seriesName" label="所属系列" min-width="180" />
        <el-table-column label="系列一口价" width="130">
          <template #default="{ row }">{{ formatYuan(row.priceCents) }}</template>
        </el-table-column>
        <el-table-column label="稀有度" width="180">
          <template #default="{ row }">
            <el-select v-model="row.rarity" size="small" :disabled="!row.selected" style="width: 140px">
              <el-option label="普通 COMMON" value="COMMON" />
              <el-option label="稀有 RARE" value="RARE" />
              <el-option label="隐藏款 HIDDEN" value="HIDDEN" />
            </el-select>
          </template>
        </el-table-column>
      </el-table>
      <div v-else-if="!loadingCandidates && !candidatesError" class="empty-inline">
        暂无可入池藏品，点击右上角按钮加载
      </div>

      <el-alert
        v-if="addError"
        type="error"
        show-icon
        class="mt-10"
        :title="`入池失败${addError.code ? `：${addError.code}` : ''}${addError.status ? `（HTTP ${addError.status}）` : ''}`"
        @close="addError = null"
      >
        <div class="error-detail">{{ addError.message }}</div>
        <div class="error-meta">
          以上为后端原始错误信息。若信息中列有已成功入池/已上链的 tokenId 或 txHash，这些已成功件不会回滚（不要当作整批失败）；
          请按明细核对，可重新加载可入池藏品查看实时状态。
        </div>
      </el-alert>
      <el-alert
        v-if="addSuccess"
        type="success"
        show-icon
        class="mt-10"
        title="入池请求成功"
        @close="addSuccess = null"
      >
        <div>
          活动 #{{ addSuccess.id }} 当前共 {{ addSuccess.totalItems }} 件，剩余 {{ addSuccess.remainingItems }} 件；
          状态 {{ boxStatusLabel(addSuccess.status) }}。
        </div>
      </el-alert>

      <div class="inline-actions mt-10">
        <el-button
          type="primary"
          :loading="itemsBusy"
          :disabled="itemsBusy || loadingCandidates"
          @click="submitItems"
        >
          {{ itemsBusy ? '逐件上链入池处理中，请勿重复提交…' : `将选中的 ${selectedCount} 件入池` }}
        </el-button>
        <span v-if="itemsBusy" class="form-tip">正在逐件抢占并调用链上转移，失败件详情会在结束后完整显示</span>
      </div>
    </section>

    <section class="sub-panel">
      <h4 class="sub-title">4. 激活活动（DRAFT → ACTIVE）</h4>
      <div class="form-tip">要求奖池非空（至少 1 件 AVAILABLE）。激活后活动才公开可见、可被用户抽取。</div>
      <el-alert
        v-if="activateError"
        type="error"
        show-icon
        class="mt-10"
        :title="`激活失败${activateError.code ? `：${activateError.code}` : ''}${activateError.status ? `（HTTP ${activateError.status}）` : ''}`"
        @close="activateError = null"
      >
        <div class="error-detail">{{ activateError.message }}</div>
      </el-alert>
      <div class="inline-actions mt-10">
        <el-button
          type="success"
          :loading="activating"
          :disabled="activating"
          @click="submitActivate"
        >
          {{ activating ? '激活中…' : '激活当前活动' }}
        </el-button>
      </div>
    </section>

    <section class="sub-panel">
      <div class="sub-head">
        <h4 class="sub-title">5. 已公开的盲盒活动（ACTIVE / ENDED）</h4>
        <el-button size="small" :loading="boxesLoading" @click="loadPublicBoxes">刷新</el-button>
      </div>
      <el-alert
        v-if="boxesError.message"
        type="error"
        show-icon
        class="mt-10"
        :title="`加载活动列表失败${boxesError.status ? `（HTTP ${boxesError.status}）` : ''}`"
        @close="clearBoxesError"
      >
        <div class="error-detail">{{ boxesError.message }}</div>
        <div v-if="boxesError.code" class="error-meta">错误码：{{ boxesError.code }}</div>
      </el-alert>
      <el-table v-if="publicBoxes.length" :data="publicBoxes" stripe class="mt-10">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="name" label="名称" min-width="150" />
        <el-table-column label="抽取价" width="120">
          <template #default="{ row }">{{ formatYuan(row.priceCents) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }"><StatusTag kind="boxStatus" :value="row.status" /></template>
        </el-table-column>
        <el-table-column label="总数 / 剩余" width="130">
          <template #default="{ row }">{{ row.totalItems }} / {{ row.remainingItems }}</template>
        </el-table-column>
        <el-table-column label="操作" width="120">
          <template #default="{ row }">
            <el-button link type="primary" @click="$router.push(`/blind-boxes/${row.id}`)">查看详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div v-else-if="!boxesLoading && !boxesError.message" class="empty-inline">暂无公开的盲盒活动</div>
    </section>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi, blindBoxApi, marketApi } from '../../api'
import StatusTag from '../../components/StatusTag.vue'
import { formatYuan, parseYuanToCents } from '../../utils/money'
import { boxStatusLabel, rarityLabel } from '../../utils/format'
import { toErrorInfo } from '../../utils/error'

const boxName = ref('')
const boxPriceYuan = ref('')
const createBusy = ref(false)
const createError = ref(null)

const draftBox = ref(null)
const targetBoxId = ref('')

const candidates = ref([])
const loadingCandidates = ref(false)
const candidatesError = ref(null)
const candidatesWarning = ref('')

const itemsBusy = ref(false)
const addError = ref(null)
const addSuccess = ref(null)

const activating = ref(false)
const activateError = ref(null)

const publicBoxes = ref([])
const boxesLoading = ref(false)
const boxesError = reactive({ message: '', code: '', status: 0 })

const selectedCount = computed(() => candidates.value.filter((c) => c.selected).length)

function resolveBoxId() {
  const raw = String(targetBoxId.value ?? '').trim()
  if (!/^\d+$/.test(raw)) return null
  const n = Number(raw)
  return Number.isInteger(n) && n > 0 ? n : null
}

function simpleError(message) {
  return { message, code: '', status: 0 }
}

async function submitCreate() {
  if (createBusy.value) return
  createError.value = null
  const name = boxName.value.trim()
  if (!name) {
    createError.value = simpleError('请填写盲盒名称')
    return
  }
  if (name.length > 100) {
    createError.value = simpleError('盲盒名称最长 100 个字符')
    return
  }
  const parsed = parseYuanToCents(boxPriceYuan.value)
  if (!parsed.ok) {
    createError.value = simpleError(parsed.error)
    return
  }
  if (parsed.cents <= 0) {
    createError.value = simpleError('抽取价格必须大于 0（单位：分）')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认创建盲盒活动「${name}」，抽取价 ${formatYuan(parsed.cents)} 测试币？初始状态为草稿（DRAFT），不对外可见。`,
      '确认创建活动',
      { confirmButtonText: '确认创建', cancelButtonText: '取消', type: 'info' }
    )
  } catch (e) {
    return
  }
  if (createBusy.value) return
  createBusy.value = true
  try {
    const res = await adminApi.createBox({ name, priceCents: parsed.cents })
    draftBox.value = res
    targetBoxId.value = String(res.id)
    addSuccess.value = null
    addError.value = null
    activateError.value = null
    boxName.value = ''
    boxPriceYuan.value = ''
    ElMessage.success(`盲盒活动已创建：ID #${res.id}，状态 ${boxStatusLabel(res.status)}`)
  } catch (err) {
    const info = toErrorInfo(err)
    createError.value = info
    ElMessage.error(info.message)
  } finally {
    createBusy.value = false
  }
}

async function loadPublicBoxes() {
  boxesLoading.value = true
  boxesError.message = ''
  boxesError.code = ''
  boxesError.status = 0
  try {
    const res = await blindBoxApi.list()
    publicBoxes.value = Array.isArray(res) ? res : []
  } catch (err) {
    const info = toErrorInfo(err)
    publicBoxes.value = []
    boxesError.message = info.message
    boxesError.code = info.code
    boxesError.status = info.status
  } finally {
    boxesLoading.value = false
  }
}

function clearBoxesError() {
  boxesError.message = ''
  boxesError.code = ''
  boxesError.status = 0
}

async function loadCandidates() {
  if (loadingCandidates.value) return
  loadingCandidates.value = true
  candidatesError.value = null
  candidatesWarning.value = ''
  try {
    const allSeries = []
    let page = 0
    let totalPages = 1
    const size = 100
    do {
      const res = await marketApi.listSeries({ page, size, sort: 'newest' })
      allSeries.push(...(res.content || []))
      totalPages = Number(res.totalPages || 0)
      page += 1
    } while (page < totalPages && page < 50)

    const failed = []
    const result = []
    for (let i = 0; i < allSeries.length; i += 5) {
      const chunk = allSeries.slice(i, i + 5)
      const settled = await Promise.allSettled(chunk.map((s) => marketApi.getSeries(s.id)))
      settled.forEach((r, idx) => {
        const s = chunk[idx]
        if (r.status === 'rejected') {
          const info = toErrorInfo(r.reason)
          failed.push(`${s.name}（#${s.id}）：${info.message}${info.code ? ` [${info.code}]` : ''}`)
          return
        }
        const d = r.value
        ;(d.tokens || [])
          .filter((t) => t.status === 'ON_SALE' && t.tokenId)
          .forEach((t) => {
            result.push({
              tokenId: t.tokenId,
              seriesId: d.id,
              seriesName: d.name,
              priceCents: d.priceCents,
              rarity: 'COMMON',
              selected: false
            })
          })
      })
    }
    candidates.value = result
    if (failed.length) {
      candidatesWarning.value = failed.join('；')
    }
  } catch (err) {
    const info = toErrorInfo(err)
    candidatesError.value = info
    candidates.value = []
  } finally {
    loadingCandidates.value = false
  }
}

async function submitItems() {
  if (itemsBusy.value) return
  addError.value = null
  addSuccess.value = null
  const id = resolveBoxId()
  if (!id) {
    addError.value = simpleError('请先创建活动或在上方填写有效的草稿活动 ID（正整数）')
    return
  }
  const selected = candidates.value.filter((c) => c.selected)
  if (selected.length === 0) {
    addError.value = simpleError('请至少勾选 1 件 ON_SALE 藏品')
    return
  }
  if (selected.length > 50) {
    addError.value = simpleError('单次最多入池 50 件，请减少勾选数量')
    return
  }
  const items = selected.map((c) => ({ tokenId: Number(c.tokenId), rarity: c.rarity }))
  try {
    await ElMessageBox.confirm(
      `确认将选中的 ${items.length} 件藏品入池到盲盒活动 #${id}？入池将逐件用创作者私钥链上转给平台托管；中途失败时已成功件不会回滚。`,
      '确认入池',
      { confirmButtonText: '确认入池', cancelButtonText: '取消', type: 'warning' }
    )
  } catch (e) {
    return
  }
  if (itemsBusy.value) return
  itemsBusy.value = true
  try {
    const res = await adminApi.addBoxItems(id, { items })
    addSuccess.value = res
    draftBox.value = { ...res }
    targetBoxId.value = String(res.id)
    ElMessage.success(`入池成功：活动 #${res.id} 共 ${res.totalItems} 件，剩余 ${res.remainingItems} 件`)
    await loadCandidates()
  } catch (err) {
    const info = toErrorInfo(err)
    addError.value = info
    ElMessage.error(info.message)
    ElMessageBox.alert(info.message, `入池失败${info.code ? `：${info.code}` : ''}${info.status ? `（HTTP ${info.status}）` : ''}`, {
      confirmButtonText: '知道了',
      type: 'error'
    }).catch(() => {})
    // 刷新可入池列表（已成功入池的件不会再显示为 ON_SALE），但不覆盖错误信息
    await loadCandidates()
  } finally {
    itemsBusy.value = false
  }
}

async function submitActivate() {
  if (activating.value) return
  activateError.value = null
  const id = resolveBoxId()
  if (!id) {
    activateError.value = simpleError('请先创建活动或在上方填写有效的草稿活动 ID（正整数）')
    return
  }
  try {
    await ElMessageBox.confirm(`确认激活盲盒活动 #${id}？激活后活动公开可见且用户可抽取，请确保奖池非空。`, '确认激活', {
      confirmButtonText: '确认激活',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch (e) {
    return
  }
  if (activating.value) return
  activating.value = true
  try {
    const res = await adminApi.activateBox(id)
    draftBox.value = { ...(draftBox.value || {}), ...res }
    ElMessage.success(`活动 #${res.id} 已激活，状态：${boxStatusLabel(res.status)}`)
    await loadPublicBoxes()
  } catch (err) {
    const info = toErrorInfo(err)
    activateError.value = info
    ElMessage.error(info.message)
  } finally {
    activating.value = false
  }
}

onMounted(() => {
  loadPublicBoxes()
})
</script>

<style scoped>
.mb-12 {
  margin-bottom: 12px;
}
.mt-10 {
  margin-top: 10px;
}
.sub-panel {
  border: 1px solid var(--border-soft);
  border-radius: 12px;
  padding: 14px;
  margin-bottom: 14px;
  background: #fff;
}
.sub-title {
  margin: 0 0 8px;
  font-size: 14px;
}
.sub-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.sub-head .sub-title {
  margin: 0;
}
.create-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}
.draft-card {
  border: 1px dashed #c7cbf5;
  border-radius: 10px;
  padding: 10px 12px;
  background: #fafbff;
}
.draft-items,
.draft-pool {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  font-size: 12px;
}
.item-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid var(--border-soft);
  background: #fff;
}
</style>
