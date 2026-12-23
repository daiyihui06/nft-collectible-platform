<template>
  <div class="app-shell">
    <AppHeader />
    <main class="app-main">
      <router-view />
    </main>
    <footer class="app-footer">
      <div class="footer-inner">
        <div class="footer-brand">岭南数字藏品平台</div>
        <div class="footer-desc">
          基于 FISCO BCOS 联盟链完成确权存证 · 图片与元数据存储于 IPFS 分布式网络
        </div>
        <div class="footer-note">
          演示环境金额为测试币，不涉及真实货币交易；所有余额、归属与价格以链上及后端记录为准
        </div>
      </div>
    </footer>
  </div>
</template>

<script setup>
import AppHeader from './components/AppHeader.vue'
</script>

<style scoped>
.app-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}
.app-main {
  flex: 1;
  width: 100%;
  max-width: 1240px;
  margin: 0 auto;
  padding: 24px 20px 48px;
  box-sizing: border-box;
}
.app-footer {
  border-top: 1px solid var(--border-soft);
  background: var(--surface);
  color: var(--muted);
}
.footer-inner {
  max-width: 1240px;
  margin: 0 auto;
  padding: 22px 20px 26px;
  text-align: center;
  line-height: 1.7;
}
.footer-brand {
  font-size: 14px;
  font-weight: 700;
  letter-spacing: 1px;
  color: var(--text);
}
.footer-desc {
  margin-top: 4px;
  font-size: 12px;
}
.footer-note {
  margin-top: 2px;
  font-size: 12px;
  opacity: 0.85;
}
@media (max-width: 720px) {
  .footer-inner {
    padding: 18px 14px 22px;
  }
}
</style>
