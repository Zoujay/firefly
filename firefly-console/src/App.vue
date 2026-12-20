<script setup lang="ts">
import { onMounted, reactive } from 'vue'
import { ARTIFACT_API, PIPELINE_API } from './api/services'

// 打开页面时检查两个后端服务能不能经同源代理访问到；只调用只读接口，不改任何数据
type ProbeState = 'checking' | 'ok' | 'down'

interface Probe {
  name: string
  module: string
  prefix: string
  url: string
  state: ProbeState
  detail: string
}

const probes = reactive<Probe[]>([
  // 流水线服务：按一个不存在的 uuid 查流水线，服务正常时返回 200 和空响应体
  {
    name: '流水线服务',
    module: 'firefly-app',
    prefix: PIPELINE_API,
    url: `${PIPELINE_API}/pipeline?uuid=${'0'.repeat(64)}`,
    state: 'checking',
    detail: '',
  },
  // 制品库服务：读第一页里的一个制品库
  {
    name: '制品库服务',
    module: 'firefly-artifact',
    prefix: ARTIFACT_API,
    url: `${ARTIFACT_API}/api/artifacts/repositories?page=1&size=1`,
    state: 'checking',
    detail: '',
  },
])

async function check(probe: Probe) {
  try {
    const res = await fetch(probe.url, { signal: AbortSignal.timeout(5000) })
    probe.state = res.ok ? 'ok' : 'down'
    probe.detail = `HTTP ${res.status}`
  } catch (e) {
    probe.state = 'down'
    probe.detail = e instanceof DOMException && e.name === 'TimeoutError' ? '5 秒内没有响应' : '请求没有发出去'
  }
}

function stateText(probe: Probe) {
  if (probe.state === 'checking') return '检查中…'
  return probe.state === 'ok' ? '已连接' : `连不上（${probe.detail}）`
}

onMounted(() => {
  probes.forEach((probe) => void check(probe))
})
</script>

<template>
  <main class="home">
    <header class="hero">
      <svg class="mark" viewBox="0 0 32 32" aria-hidden="true">
        <circle class="halo" cx="19.6" cy="19.6" r="10.6" />
        <circle class="halo2" cx="19.4" cy="19.4" r="6.8" />
        <ellipse class="wing" cx="17.3" cy="10.9" rx="2.3" ry="4.6" transform="rotate(38 17.3 10.9)" />
        <ellipse class="wing" cx="10.9" cy="17.3" rx="2.3" ry="4.6" transform="rotate(52 10.9 17.3)" />
        <ellipse class="glow" cx="19" cy="19" rx="3.5" ry="4.9" transform="rotate(-45 19 19)" />
        <ellipse class="body" cx="14" cy="14" rx="2.3" ry="2.9" transform="rotate(-45 14 14)" />
        <circle class="body" cx="10.9" cy="10.9" r="2" />
        <path class="ant" d="M9.6 9.3C8.9 7.6 8 6.6 6.4 6.1M9.3 9.6C7.6 8.9 6.6 8 6.1 6.4" />
      </svg>
      <h1>Firefly 控制台</h1>
      <p class="lede">前端工程已经搭好，后续的页面会放在这里。下面是两个后端服务现在的连通情况。</p>
    </header>

    <ul class="services" aria-label="后端服务">
      <li v-for="probe in probes" :key="probe.module" class="service">
        <span class="dot" :class="probe.state" aria-hidden="true"></span>
        <div class="meta">
          <div class="name">{{ probe.name }}<code>{{ probe.module }}</code></div>
          <div class="via">经 <code>{{ probe.prefix }}</code> 转发</div>
        </div>
        <span class="state" role="status">{{ stateText(probe) }}</span>
      </li>
    </ul>

    <p class="hint">
      连不上时先确认对应的服务已经启动；后端不在本机默认端口时，在 <code>.env.local</code> 里设置
      <code>FIREFLY_PIPELINE_URL</code> 和 <code>FIREFLY_ARTIFACT_URL</code>，再重新运行 <code>npm run dev</code>。
    </p>
  </main>
</template>

<style scoped>
.home {
  max-width: 720px;
  margin: 0 auto;
  padding: 96px 24px 64px;
}

.hero {
  text-align: center;
}

/* Firefly 标志：颜色跟着设计变量走，深色模式下也看得清 */
.mark {
  width: 48px;
  height: 48px;
}
.mark .halo {
  fill: var(--accent);
  opacity: 0.14;
}
.mark .halo2 {
  fill: var(--accent);
  opacity: 0.22;
}
.mark .glow {
  fill: var(--accent);
}
.mark .body {
  fill: var(--text);
}
.mark .wing {
  fill: var(--surface);
  stroke: var(--text);
  stroke-width: 1.05;
  opacity: 0.92;
}
.mark .ant {
  fill: none;
  stroke: var(--text);
  stroke-width: 1.15;
  stroke-linecap: round;
}

h1 {
  margin: 12px 0 8px;
  font-family: var(--serif);
  font-size: 34px;
  font-weight: 500;
  line-height: 1.25;
}

.lede {
  max-width: 34em;
  margin: 0 auto;
  color: var(--text-2);
}

.services {
  margin: 40px 0 0;
  padding: 0;
  list-style: none;
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--surface);
}

.service {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px 20px;
}
.service + .service {
  border-top: 1px solid var(--border);
}

.dot {
  flex: none;
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: var(--muted);
}
.dot.ok {
  background: var(--ok);
}
.dot.down {
  background: var(--bad);
}

.meta {
  flex: 1;
  min-width: 0;
}
.name {
  font-weight: 600;
}
.name code {
  margin-left: 8px;
  font-weight: 400;
  color: var(--muted);
}
.via {
  font-size: 13px;
  color: var(--text-2);
}

.state {
  font-size: 13px;
  color: var(--text-2);
  white-space: nowrap;
}

.hint {
  margin-top: 16px;
  font-size: 13px;
  color: var(--muted);
  text-align: center;
}
</style>
