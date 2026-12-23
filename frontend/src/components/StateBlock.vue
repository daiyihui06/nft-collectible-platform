<template>
  <div class="state-block">
    <div v-if="loading" class="state-loading">
      <el-skeleton :rows="rows" animated />
      <div class="loading-text">{{ loadingText }}</div>
    </div>
    <el-alert
      v-else-if="error"
      type="error"
      :closable="false"
      show-icon
      :title="errorTitle"
      class="state-error"
    >
      <div class="error-detail">{{ error }}</div>
      <div v-if="metaText" class="error-meta">{{ metaText }}</div>
      <div class="error-actions">
        <el-button type="primary" size="small" @click="$emit('retry')">重新加载</el-button>
      </div>
    </el-alert>
    <div v-else-if="empty" class="state-empty">
      <slot name="empty">
        <el-empty :description="emptyText" :image-size="80" />
      </slot>
    </div>
    <slot v-else />
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { errorMetaText } from '../utils/error'

const props = defineProps({
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  errorCode: { type: String, default: '' },
  errorStatus: { type: Number, default: 0 },
  errorTitle: { type: String, default: '请求失败' },
  empty: { type: Boolean, default: false },
  loadingText: { type: String, default: '加载中…' },
  emptyText: { type: String, default: '暂无数据' },
  rows: { type: Number, default: 4 }
})

defineEmits(['retry'])

const metaText = computed(() =>
  errorMetaText({ status: props.errorStatus, code: props.errorCode })
)
</script>

<style scoped>
.state-loading {
  padding: 8px 0;
}
.loading-text {
  color: var(--muted);
  font-size: 12px;
  margin-top: 8px;
}
.state-error {
  border-radius: 10px;
}
.error-detail {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.55;
}
.error-actions {
  margin-top: 10px;
}
</style>
