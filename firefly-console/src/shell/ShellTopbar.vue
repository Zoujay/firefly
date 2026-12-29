<script setup lang="ts">
// 顶栏（header#topbar）：抽屉按钮、面包屑、页面自己的操作按钮（#top-actions，页面用 <PageActions> 放进来）和常驻的快捷键按钮
import { computed } from 'vue'
import Icon from '../components/Icon.vue'
import { navState } from './nav'
import { currentMeta } from './page'
import { PageActionsOutlet } from './PageActionsOutlet'
import { ui } from './ui'

const crumbs = computed(() => (currentMeta.value ? currentMeta.value.crumbs : []))
// 面包屑的 key 带上导航和页面原地重画的次数：静态页每次 render() 都重写 #crumbs，每次导航和原地重画时面包屑都重新生成
// （焦点在上面就丢了，比如在执行记录上用回车点了面包屑里的“流水线”，骨架期间焦点落在 body 上）
const crumbKey = (i: number): string => `${navState.key}-${navState.redraws}-${i}`
</script>

<template>
  <header :class="['topbar', { scrolled: ui.scrolled }]" id="topbar">
    <div class="topbar-in" id="topbar-in">
      <button
        type="button"
        class="btn icon ghost menu-btn"
        id="menu-btn"
        aria-label="打开导航"
        aria-controls="sidebar"
        :aria-expanded="ui.navOpen"
      >
        <Icon name="menu" />
      </button>
      <nav class="crumbs" id="crumbs" aria-label="当前位置">
        <template v-for="(c, i) in crumbs" :key="crumbKey(i)">
          <span v-if="i === crumbs.length - 1" class="cur" aria-current="page">{{ c[0] }}</span>
          <template v-else>
            <a v-if="c[1]" :href="c[1]">{{ c[0] }}</a>
            <span v-else style="padding:3px 6px">{{ c[0] }}</span>
            <span class="sep">
              <Icon name="chevR" />
            </span>
          </template>
        </template>
      </nav>
      <!-- 页面的操作按钮：页面里 <PageActions> 的内容 -->
      <div class="top-actions" id="top-actions">
        <PageActionsOutlet />
      </div>
      <!-- 顶栏最右边常驻一个快捷键按钮，页面自己的操作按钮在它左边 -->
      <button type="button" class="btn icon ghost kx-help-btn" id="kx-help-btn" aria-label="键盘快捷键" title="键盘快捷键（?）">
        <Icon name="keyboard" />
      </button>
    </div>
  </header>
</template>
