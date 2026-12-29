<script setup lang="ts">
// 外壳：DOM 结构和静态页 <body> 里的一样（跳转链接、.app、侧边栏、遮罩、顶栏、main#main > #view、提示、对话框），
// 页面渲染在 #view 里。每次导航先显示 160 毫秒的骨架，再显示页面（见 shell/nav.ts）
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watchEffect } from 'vue'
import { RouterView } from 'vue-router'
import PageSkeleton from './components/PageSkeleton.vue'
import { installShellEvents } from './shell/events'
import KbxChordBar from './shell/KbxChordBar.vue'
import ModalHost from './shell/ModalHost.vue'
import { PageDelay, navState, revealed } from './shell/nav'
import PageApiPanel from './shell/PageApiPanel.vue'
import { currentMeta } from './shell/page'
import ShellSidebar from './shell/ShellSidebar.vue'
import ShellTopbar from './shell/ShellTopbar.vue'
import ToastHost from './shell/ToastHost.vue'

const meta = currentMeta
const viewClass = computed(() => ['content', { wide: !!(meta.value && meta.value.wide) }])
// 标签页标题：“页面标题 · Firefly”
watchEffect(() => { if (meta.value) document.title = `${meta.value.title} · Firefly` })

// 骨架换成页面之后：窗口滚回顶部，标题 h1 获得焦点（tabindex -1，不滚动）；第一次打开时焦点不动。
// 骨架期间页面被原地重画过时（见 shell/nav.ts 的 repaintInstant），窗口停在原来的位置，焦点也不动
function onRevealed(): void {
  const focus = navState.focus
  const y = revealed()
  void nextTick(() => {
    window.scrollTo(0, y)
    const h = document.querySelector<HTMLElement>('#view h1')
    if (h && focus) { h.setAttribute('tabindex', '-1'); h.focus({ preventScroll: true }) }
  })
}

const view = ref<HTMLElement | null>(null)
let uninstall: (() => void) | null = null
onMounted(() => { if (view.value) uninstall = installShellEvents(view.value) })
onBeforeUnmount(() => { if (uninstall) uninstall() })
</script>

<template>
  <a class="skip" href="#main">跳到主要内容</a>
  <div class="app">
    <ShellSidebar />
    <div class="scrim" id="scrim"></div>
    <div class="main-wrap">
      <ShellTopbar />
      <main id="main" tabindex="-1">
        <div ref="view" id="view" :class="viewClass">
          <RouterView v-slot="{ Component }">
            <Suspense v-if="Component" :key="navState.key" @resolve="onRevealed">
              <div :class="navState.still ? 'page still' : 'page'">
                <PageApiPanel />
                <component :is="Component" />
                <PageDelay />
              </div>
              <template #fallback>
                <PageSkeleton />
              </template>
            </Suspense>
          </RouterView>
        </div>
      </main>
    </div>
  </div>
  <ToastHost />
  <ModalHost />
  <KbxChordBar />
</template>
