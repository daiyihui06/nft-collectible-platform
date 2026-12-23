<template>
  <div class="cid-image" :style="{ aspectRatio: ratio }">
    <img
      v-if="cid && !failed"
      :src="url"
      :alt="alt"
      loading="lazy"
      @error="failed = true"
    />
    <div v-else class="fallback">
      <div class="fallback-title">{{ cid ? '图片加载失败' : '暂无图片' }}</div>
      <div v-if="cid" class="fallback-cid mono">CID: {{ cid }}</div>
      <div v-if="cid" class="fallback-tip">请检查 VITE_IPFS_GATEWAY 网关是否可访问</div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ipfsUrl } from '../utils/format'

const props = defineProps({
  cid: { type: String, default: '' },
  alt: { type: String, default: '藏品图片' },
  ratio: { type: String, default: '1 / 1' }
})

const failed = ref(false)
const url = computed(() => ipfsUrl(props.cid))

watch(
  () => props.cid,
  () => {
    failed.value = false
  }
)
</script>

<style scoped>
.cid-image {
  width: 100%;
  background: linear-gradient(135deg, #eef1ff 0%, #f7f4ff 55%, #eef7ff 100%);
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
}
.cid-image img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.fallback {
  padding: 14px;
  text-align: center;
  color: #7c8499;
  width: 100%;
}
.fallback-title {
  font-weight: 600;
  font-size: 13px;
}
.fallback-cid {
  margin-top: 6px;
  font-size: 11px;
  color: #8f97ab;
}
.fallback-tip {
  margin-top: 4px;
  font-size: 11px;
  color: #a3aabd;
}
</style>
