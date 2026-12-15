<template>
  <div class="fp-shell">
    <header class="fp-header">
      <div class="fp-brand">
        <span class="fp-logo-badge">FP</span>
        <div>
          <div class="fp-brand-name">ForgePulse IIoT</div>
          <div class="fp-brand-sub">工业设备高频采集 · OEE 实时计算 · 动态规则告警</div>
        </div>
      </div>

      <nav class="fp-nav">
        <router-link to="/" class="fp-nav-item" active-class="active" exact>产线实时大屏</router-link>
        <router-link to="/devices" class="fp-nav-item" active-class="active">设备监控与影子控制</router-link>
        <router-link to="/alerts" class="fp-nav-item" active-class="active">告警规则与事件中心</router-link>
      </nav>

      <div class="fp-header-meta">
        <span class="fp-tech-pill">TDengine 3 + EMQX 5 + Redis 7</span>
      </div>
    </header>

    <main class="fp-main">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.fp-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

.fp-header {
  height: 64px;
  padding: 0 24px;
  background: rgba(11, 17, 32, 0.92);
  backdrop-filter: blur(10px);
  border-bottom: 1px solid var(--fp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  position: sticky;
  top: 0;
  z-index: 50;
}

.fp-brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.fp-logo-badge {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  background: linear-gradient(135deg, #0ea5e9, #2563eb);
  color: #fff;
  font-weight: 800;
  font-size: 15px;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 14px rgba(14, 165, 233, 0.35);
}

.fp-brand-name {
  font-size: 16px;
  font-weight: 700;
  color: #f8fafc;
}

.fp-brand-sub {
  font-size: 11px;
  color: var(--fp-muted);
}

.fp-nav {
  display: flex;
  gap: 8px;
}

.fp-nav-item {
  color: #cbd5e1;
  text-decoration: none;
  padding: 8px 16px;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 500;
  transition: all 0.2s ease;
}

.fp-nav-item:hover {
  background: rgba(56, 189, 248, 0.1);
  color: #fff;
}

.fp-nav-item.active {
  background: rgba(56, 189, 248, 0.18);
  color: #38bdf8;
  border: 1px solid rgba(56, 189, 248, 0.35);
}

.fp-tech-pill {
  font-size: 12px;
  padding: 5px 10px;
  border-radius: 999px;
  background: rgba(34, 197, 94, 0.12);
  border: 1px solid rgba(34, 197, 94, 0.3);
  color: #86efac;
}

.fp-main {
  flex: 1;
  padding: 20px 24px 32px;
  max-width: 1560px;
  width: 100%;
  margin: 0 auto;
}
</style>
