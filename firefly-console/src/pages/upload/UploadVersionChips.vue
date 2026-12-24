<script setup lang="ts">
// 版本建议（静态页的 versionChips()，画在 #up-vchips 里）：这个上传名最新正式版本的下一个补丁版本、覆盖已有的 SNAPSHOT，
// 以及已有的版本（GET …/artifacts?uploadName= 读到的）。还在读时什么也不显示，读不到时说明原因。
// 输入时的 refreshLive() 整块重建它；读到数据时内容变了才重建
import ApiTag from '../../components/ApiTag.vue'
import NobrText from '../../components/NobrText.vue'
import { useUploadCtl, type VChipsView } from './controller'

defineProps<{ v: VChipsView | null }>()
const up = useUploadCtl()
</script>

<template>
  <template v-if="v">
    <p v-if="v.err" class="help ux-have">没能读到 <NobrText :text="v.un" /> 已有的版本：{{ v.err }}</p>
    <p v-else-if="!v.s" class="help ux-have"><NobrText :text="v.un" /> 在这个库里还没有版本，可以从 <button type="button" class="chip mono" data-ver="1.0.0" @click="up.pickVersion('1.0.0')">1.0.0</button> 开始。</p>
    <template v-else>
      <div v-if="v.s.next || v.s.snaps.length" class="chips ux-vs">
        <span class="help">建议</span>
        <button
          v-if="v.s.next"
          type="button"
          class="chip mono"
          :data-ver="v.s.next"
          :title="`最新正式版本 ${v.s.latest} 的下一个补丁版本`"
          @click="up.pickVersion(v.s.next)"
        >{{ v.s.next }}</button>
        <button
          v-for="(x, i) in v.s.snaps"
          :key="i"
          type="button"
          class="chip"
          :data-ver="x"
          title="会原地覆盖已有的 SNAPSHOT，返回 200"
          @click="up.pickVersion(x)"
        >覆盖 <span class="mono">{{ x }}</span></button>
        <ApiTag m="GET" path="…/artifacts?uploadName=" :svc="9998" note="读这个上传名已有的版本" />
      </div>
      <p class="help ux-have"><NobrText :text="v.un" /> 已有 {{ v.s.count }} 个版本：<template v-for="(x, i) in v.s.all" :key="i">{{ i ? '、' : '' }}<span class="nobr">{{ x }}</span></template>{{ v.s.count > 6 ? ' 等' : '' }}。正式版本不能再传同一个版本号。</p>
    </template>
  </template>
</template>
