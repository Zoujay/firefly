<script setup lang="ts">
// 页面顶部的接口标注面板（静态页的 apiPanel）：外壳按页面的 api 信息渲染，页面自己不用放
import { computed } from 'vue'
import type { ApiAnnotation } from '../shell/page'
import ApiTag from './ApiTag.vue'

const props = defineProps<{ a: ApiAnnotation }>()
const lv = computed(() => ({ yes: ['yes', '后端已支持'], partial: ['partial', '部分支持'], no: ['no', '后端暂无接口'] })[props.a.level])
</script>

<template>
  <aside class="api-panel" aria-label="接口标注">
    <div class="ap-head">
      <span :class="'ap-level ' + lv[0]">{{ lv[1] }}</span>
      <span>{{ a.title }}</span>
      <span class="t2" style="font-weight:400">· 按现有后端代码标注</span>
    </div>
    <div class="ap-cols">
      <div>
        <h4>用到的接口</h4>
        <ul>
          <template v-if="a.uses.length">
            <li v-for="(u, i) in a.uses" :key="i">
              <ApiTag :m="u[0].m" :path="u[0].path" :svc="u[0].svc" :note="u[0].note" />
              <span>{{ u[1] }}</span>
            </li>
          </template>
          <li v-else>无</li>
        </ul>
      </div>
      <div class="ap-miss">
        <h4>还缺什么</h4>
        <ul>
          <li v-for="(m, i) in a.missing" :key="i">{{ m }}</li>
        </ul>
      </div>
    </div>
  </aside>
</template>
