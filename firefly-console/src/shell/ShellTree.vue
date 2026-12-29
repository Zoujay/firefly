<script setup lang="ts">
// 导航树（nav#tree）：每个服务一个列表入口，分组可以展开收起（保存在 firefly.tree），子页面高亮它所属的列表
import { computed, onMounted, watch } from 'vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import { navState } from './nav'
import { currentMeta } from './page'
import { markActive, renderTree, treeModel, treeSection } from './tree'
import { treeFade, ui } from './ui'

const nodes = computed(() => treeModel())
const nav = computed(() => (currentMeta.value ? currentMeta.value.nav : ''))
const section = computed(() => treeSection(nav.value))
// nav 是页面自己的名字：列表页本身标 aria-current="page"，它下面的子页面把所属的列表标成 aria-current="true"
const current = (key: string): 'page' | 'true' | undefined => (section.value && key === section.value ? (key === nav.value ? 'page' : 'true') : undefined)

// 静态页每次导航都先重画导航树（对上一次高亮的入口做一次 markActive），再对新页面做 markActive。
// 其余重画导航树的时刻由调用 renderTree 的地方负责：新建流水线、新建或删除制品库、上传之后由页面调用，
// 模拟执行、重试和部署超时之后由外壳的刷新调用（见 page.ts）；树上的数字本来就跟着数据变
watch([() => navState.key, nav], () => {
  renderTree()
  markActive(nav.value)
})
onMounted(treeFade)
</script>

<template>
  <nav :class="['side-nav', { 't-more': ui.treeMore }]" id="tree" aria-label="服务导航" @scroll.passive="treeFade">
    <ul class="tree">
      <template v-for="n in nodes" :key="'group' in n ? n.group : n.key">
        <li v-if="'group' in n" :class="['t-group', { collapsed: ui.tree[n.group] === false }]" :data-group="n.group">
          <button
            type="button"
            class="t-item t-toggle"
            :aria-expanded="ui.tree[n.group] !== false"
            :aria-controls="'tg-' + n.group"
            :data-toggle="n.group"
          >
            <span class="t-chev">
              <Icon name="chevR" />
            </span>
            <span v-if="n.icon" class="t-ico">
              <Icon :name="n.icon" />
            </span>
            <span class="t-label">{{ n.label }}</span>
            <NoApiTag v-if="n.extra" :tip="n.extra[0]" :label="n.extra[1]" />
            <span v-if="n.count != null" class="t-count">{{ n.count }}</span>
          </button>
          <div class="t-kids" :id="'tg-' + n.group">
            <ul>
              <li v-for="k in n.kids" :key="k.key">
                <a class="t-item" :href="k.href" :data-key="k.key" :aria-current="current(k.key)">
                  <span v-if="k.icon" class="t-ico">
                    <Icon :name="k.icon" />
                  </span>
                  <span class="t-label">{{ k.label }}</span>
                </a>
              </li>
            </ul>
          </div>
        </li>
        <li v-else>
          <a class="t-item" :href="n.href" :data-key="n.key" :aria-current="current(n.key)">
            <span class="t-chev" style="visibility:hidden">
              <Icon name="chevR" />
            </span>
            <span v-if="n.icon" class="t-ico">
              <Icon :name="n.icon" />
            </span>
            <span class="t-label">{{ n.label }}</span>
          </a>
        </li>
      </template>
    </ul>
  </nav>
</template>
