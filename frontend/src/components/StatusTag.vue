<template>
  <el-tag :type="tagType" size="small" effect="light">{{ label }}</el-tag>
</template>

<script setup>
import { computed } from 'vue'
import { enumLabel, enumTagType } from '../utils/format'

const props = defineProps({
  kind: { type: String, required: true },
  value: { type: [String, Number], default: '' }
})

const label = computed(() => enumLabel(props.kind, props.value))
const tagType = computed(() => enumTagType(props.kind, props.value))
</script>
