<template>
  <span class="copy-text-wrap">
    <span class="mono copy-text">{{ display }}</span>
    <el-button
      v-if="value"
      link
      type="primary"
      size="small"
      class="copy-btn"
      @click="copy"
    >
      复制
    </el-button>
  </span>
</template>

<script setup>
import { computed } from 'vue'
import { ElMessage } from 'element-plus'
import { displayValue } from '../utils/format'

const props = defineProps({
  value: { type: [String, Number], default: '' }
})

const display = computed(() => displayValue(props.value))

async function copy() {
  const text = String(props.value)
  try {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const textarea = document.createElement('textarea')
      textarea.value = text
      textarea.style.position = 'fixed'
      textarea.style.opacity = '0'
      document.body.appendChild(textarea)
      textarea.select()
      document.execCommand('copy')
      document.body.removeChild(textarea)
    }
    ElMessage.success('已复制')
  } catch (e) {
    ElMessage.error('复制失败，请手动选择文本复制')
  }
}
</script>

<style scoped>
.copy-text-wrap {
  display: inline-flex;
  align-items: flex-start;
  gap: 4px;
  max-width: 100%;
}
.copy-btn {
  flex: none;
  padding: 0 2px;
  height: auto;
}
</style>
