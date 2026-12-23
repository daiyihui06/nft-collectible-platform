<template>
  <div class="panel not-found">
    <el-empty description="页面不存在">
      <el-button type="primary" @click="$router.push('/')">返回集市首页</el-button>
    </el-empty>
  </div>
</template>

<style scoped>
.not-found {
  padding: 48px 20px;
}
</style>
