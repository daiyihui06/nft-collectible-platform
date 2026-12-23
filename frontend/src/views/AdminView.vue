<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">管理后台</h1>
        <p class="page-subtitle">仅管理员可访问：路由守卫与接口权限双重校验</p>
      </div>
    </div>

    <section class="panel admin-shell">
      <el-tabs v-model="activeTab">
        <el-tab-pane label="创作者申请审核" name="creator">
          <AdminCreatorApps v-if="activeTab === 'creator'" />
        </el-tab-pane>
        <el-tab-pane label="实名审核" name="kyc">
          <AdminKyc v-if="activeTab === 'kyc'" />
        </el-tab-pane>
        <el-tab-pane label="藏品审核" name="series">
          <AdminSeriesReview v-if="activeTab === 'series'" />
        </el-tab-pane>
        <el-tab-pane label="用户管理" name="users">
          <AdminUsers v-if="activeTab === 'users'" />
        </el-tab-pane>
        <el-tab-pane label="订单管理" name="orders">
          <AdminOrders v-if="activeTab === 'orders'" />
        </el-tab-pane>
        <el-tab-pane label="统计数据" name="stats">
          <AdminStats v-if="activeTab === 'stats'" />
        </el-tab-pane>
        <el-tab-pane label="盲盒配置" name="boxes">
          <AdminBlindBoxes v-if="activeTab === 'boxes'" />
        </el-tab-pane>
      </el-tabs>
    </section>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import AdminCreatorApps from './admin/AdminCreatorApps.vue'
import AdminKyc from './admin/AdminKyc.vue'
import AdminSeriesReview from './admin/AdminSeriesReview.vue'
import AdminUsers from './admin/AdminUsers.vue'
import AdminOrders from './admin/AdminOrders.vue'
import AdminStats from './admin/AdminStats.vue'
import AdminBlindBoxes from './admin/AdminBlindBoxes.vue'

const activeTab = ref('creator')
</script>

<style scoped>
.admin-shell {
  padding-top: 8px;
}
</style>
