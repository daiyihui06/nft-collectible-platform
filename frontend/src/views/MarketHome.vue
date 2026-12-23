<template>
  <div class="page">
    <section class="hero">
      <div class="hero-copy">
        <div class="hero-eyebrow">岭南数字藏品 · 链上典藏</div>
        <h1 class="hero-title">收藏岭南之美，典藏于链上</h1>
        <p class="hero-desc">
          汇聚岭南城市记忆、国潮非遗、摄影与数字艺术等精选系列。每件作品均以 FISCO BCOS 联盟链完成确权存证，
          图片与元数据永久存储于 IPFS 分布式网络。
        </p>
      </div>
      <div class="hero-actions">
        <el-button type="primary" size="large" @click="scrollToBoxes">探索盲盒</el-button>
        <el-button size="large" @click="scrollToSeries">浏览集市</el-button>
      </div>
    </section>

    <section id="series-section" class="panel">
      <div class="section-head">
        <h2 class="section-title">集市系列</h2>
        <span class="muted">精选审核通过的发行系列，限量发行，售完即止</span>
      </div>

      <div class="toolbar search-bar">
        <el-input
          v-model="filters.keyword"
          placeholder="搜索名称 / 描述关键词"
          clearable
          style="width: 240px"
          @keyup.enter="handleSearch"
        />
        <el-input
          v-model="filters.category"
          placeholder="分类（如：数字艺术）"
          clearable
          style="width: 190px"
          @keyup.enter="handleSearch"
        />
        <el-select v-model="filters.sort" style="width: 150px" @change="handleSearch">
          <el-option label="最新上架" value="newest" />
          <el-option label="价格从低到高" value="price_asc" />
          <el-option label="价格从高到低" value="price_desc" />
        </el-select>
        <el-button type="primary" @click="handleSearch">搜索</el-button>
        <el-button @click="handleReset">重置</el-button>
      </div>

      <StateBlock
        :loading="seriesLoading"
        :error="seriesError.message"
        :error-code="seriesError.code"
        :error-status="seriesError.status"
        :empty="!seriesLoading && !seriesError.message && seriesPage.content.length === 0"
        empty-text="没有符合条件的系列"
        loading-text="正在加载集市系列…"
        @retry="loadSeries"
      >
        <div class="card-grid">
          <router-link
            v-for="item in seriesPage.content"
            :key="item.id"
            :to="`/market/series/${item.id}`"
            class="hover-card series-card"
          >
            <CidImage :cid="item.imageCid" :alt="item.name" ratio="1 / 1" />
            <div class="card-body">
              <div class="card-title-row">
                <span class="card-title">{{ item.name }}</span>
                <el-tag size="small" effect="plain">{{ item.category }}</el-tag>
              </div>
              <div class="creator-line">
                创作者：{{ item.creator?.nickname || item.creator?.username || '—' }}
              </div>
              <div class="price-line">
                <span class="price">{{ formatYuan(item.priceCents) }}</span>
                <span class="muted">测试币 / 份</span>
              </div>
              <div class="meta-line">
                <span>剩余 {{ item.remainingCount }} / 发行 {{ item.editionCount }}</span>
                <span>版税 {{ item.royaltyPercent }}%</span>
              </div>
            </div>
          </router-link>
        </div>
        <div class="pagination-row">
          <el-pagination
            v-model:current-page="filters.page"
            :page-size="filters.size"
            :total="seriesPage.totalElements"
            layout="total, prev, pager, next"
            background
            @current-change="loadSeries"
          />
        </div>
      </StateBlock>
    </section>

    <section id="boxes-section" class="panel">
      <div class="section-head">
        <h2 class="section-title">盲盒专区</h2>
        <span class="muted">公开奖池构成与剩余；抽中结果以链上转移成功为准</span>
      </div>
      <StateBlock
        :loading="boxLoading"
        :error="boxError.message"
        :error-code="boxError.code"
        :error-status="boxError.status"
        :empty="!boxLoading && !boxError.message && boxes.length === 0"
        empty-text="暂无进行中或已结束的盲盒活动"
        loading-text="正在加载盲盒活动…"
        @retry="loadBoxes"
      >
        <div class="card-grid">
          <router-link
            v-for="box in boxes"
            :key="box.id"
            :to="`/blind-boxes/${box.id}`"
            class="hover-card box-card"
          >
            <div class="box-top">
              <span class="box-icon">🎁</span>
              <StatusTag kind="boxStatus" :value="box.status" />
            </div>
            <div class="box-name">{{ box.name }}</div>
            <div class="price-line">
              <span class="price">{{ formatYuan(box.priceCents) }}</span>
              <span class="muted">测试币 / 次</span>
            </div>
            <div class="meta-line">
              <span>剩余 {{ box.remainingItems }} / 共 {{ box.totalItems }} 件</span>
              <span>活动 #{{ box.id }}</span>
            </div>
          </router-link>
        </div>
      </StateBlock>
    </section>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { marketApi, blindBoxApi } from '../api'
import StateBlock from '../components/StateBlock.vue'
import CidImage from '../components/CidImage.vue'
import StatusTag from '../components/StatusTag.vue'
import { formatYuan } from '../utils/money'
import { toErrorInfo } from '../utils/error'

const filters = reactive({
  keyword: '',
  category: '',
  sort: 'newest',
  page: 0,
  size: 12
})

const seriesLoading = ref(true)
const seriesError = reactive({ message: '', code: '', status: 0 })
const seriesPage = ref({ content: [], page: 0, size: 12, totalElements: 0, totalPages: 0 })

const boxLoading = ref(true)
const boxError = reactive({ message: '', code: '', status: 0 })
const boxes = ref([])

function resetError(target) {
  target.message = ''
  target.code = ''
  target.status = 0
}

async function loadSeries() {
  seriesLoading.value = true
  resetError(seriesError)
  try {
    const params = {
      sort: filters.sort,
      page: filters.page,
      size: filters.size
    }
    if (filters.keyword.trim()) params.keyword = filters.keyword.trim()
    if (filters.category.trim()) params.category = filters.category.trim()
    const res = await marketApi.listSeries(params)
    seriesPage.value = {
      content: res.content || [],
      page: res.page ?? 0,
      size: res.size ?? filters.size,
      totalElements: res.totalElements ?? 0,
      totalPages: res.totalPages ?? 0
    }
  } catch (err) {
    const info = toErrorInfo(err)
    seriesError.message = info.message
    seriesError.code = info.code
    seriesError.status = info.status
    seriesPage.value = { content: [], page: 0, size: filters.size, totalElements: 0, totalPages: 0 }
  } finally {
    seriesLoading.value = false
  }
}

function handleSearch() {
  filters.page = 0
  loadSeries()
}

function handleReset() {
  filters.keyword = ''
  filters.category = ''
  filters.sort = 'newest'
  filters.page = 0
  loadSeries()
}

async function loadBoxes() {
  boxLoading.value = true
  resetError(boxError)
  try {
    const res = await blindBoxApi.list()
    boxes.value = Array.isArray(res) ? res : []
  } catch (err) {
    const info = toErrorInfo(err)
    boxError.message = info.message
    boxError.code = info.code
    boxError.status = info.status
    boxes.value = []
  } finally {
    boxLoading.value = false
  }
}

function scrollToBoxes() {
  document.getElementById('boxes-section')?.scrollIntoView({ behavior: 'smooth' })
}

function scrollToSeries() {
  document.getElementById('series-section')?.scrollIntoView({ behavior: 'smooth' })
}

onMounted(() => {
  loadSeries()
  loadBoxes()
})
</script>

<style scoped>
.hero {
  position: relative;
  overflow: hidden;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 24px;
  flex-wrap: wrap;
  padding: 32px 28px;
  border-radius: 18px;
  background: linear-gradient(120deg, #3f3fd6 0%, #5b5ce2 38%, #8b5cf6 72%, #a06bff 100%);
  color: #fff;
  box-shadow: 0 16px 40px rgba(77, 70, 229, 0.25);
}
.hero::before {
  content: '';
  position: absolute;
  width: 320px;
  height: 320px;
  right: -90px;
  top: -150px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.22) 0%, rgba(255, 255, 255, 0) 70%);
  pointer-events: none;
}
.hero::after {
  content: '';
  position: absolute;
  width: 220px;
  height: 220px;
  left: 38%;
  bottom: -150px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 205, 150, 0.24) 0%, rgba(255, 205, 150, 0) 70%);
  pointer-events: none;
}
.hero-copy,
.hero-actions {
  position: relative;
  z-index: 1;
}
.hero-eyebrow {
  font-size: 12px;
  letter-spacing: 2px;
  opacity: 0.85;
  text-transform: uppercase;
}
.hero-title {
  margin: 8px 0 10px;
  font-size: 30px;
  line-height: 1.3;
  letter-spacing: 1px;
}
.hero-desc {
  margin: 0;
  max-width: 660px;
  font-size: 13px;
  opacity: 0.92;
  line-height: 1.7;
}
.hero-actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}
.hero-actions .el-button {
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.4);
  color: #fff;
}
.hero-actions .el-button--primary {
  background: #fff;
  border-color: #fff;
  color: #4f46e5;
}
.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.section-head .section-title {
  margin: 0;
}
.search-bar {
  margin-bottom: 16px;
}
.series-card {
  display: flex;
  flex-direction: column;
}
.card-body {
  padding: 12px 14px 14px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.card-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.card-title {
  font-weight: 700;
  font-size: 15px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.creator-line {
  color: var(--muted);
  font-size: 12px;
}
.price-line {
  display: flex;
  align-items: baseline;
  gap: 6px;
}
.price {
  font-size: 18px;
  font-weight: 800;
  color: var(--primary);
}
.meta-line {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  color: var(--muted);
  font-size: 12px;
}
.box-card {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  background: linear-gradient(145deg, #ffffff 0%, #faf7ff 100%);
}
.box-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.box-icon {
  font-size: 26px;
}
.box-name {
  font-weight: 700;
  font-size: 16px;
}
@media (max-width: 720px) {
  .hero {
    padding: 24px 18px;
  }
  .hero-title {
    font-size: 22px;
    letter-spacing: 0;
  }
  .hero-actions {
    width: 100%;
  }
  .hero-actions .el-button {
    flex: 1;
  }
}
</style>
