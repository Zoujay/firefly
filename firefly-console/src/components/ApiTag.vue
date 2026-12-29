<script setup lang="ts">
// 接口标注（静态页的 api(m, path, svc, note)）：打开“接口标注”时才显示。路径在“/”后面、“?”和“&”前面可以折行（第一个“/”除外），
// 端口 :9998 是一个整体，不会被拆开或裁掉
import { computed } from 'vue'

const props = withDefaults(defineProps<{ m: string; path: string; svc?: 9998 | 9999; note?: string }>(), { svc: 9999, note: '' })
const title = computed(() => (props.svc === 9998 ? '制品库服务 localhost:9998' : '流水线服务 localhost:9999') + (props.note ? ' · ' + props.note : ''))
// 路径切成几段文字，null 表示一个 <wbr>。和静态页拼出来的文字节点一致：方法后面的空格和第一段路径连在一起，
// :9998 前面的空格和最后一段连在一起（拆成单独的文字节点时，字形位置会有细微的差别）
const tokens = computed(() => {
  const out: Array<string | null> = []
  let buf = ' '
  const flush = () => { if (buf) { out.push(buf); buf = '' } }
  for (let i = 0; i < props.path.length; i++) {
    const c = props.path[i]
    if (c === '?' || c === '&') { flush(); out.push(null); buf = c }
    else if (c === '/' && i > 0) { buf += c; flush(); out.push(null) }
    else buf += c
  }
  if (props.svc === 9998) buf += ' '
  flush()
  return out
})
</script>

<template>
  <span class="api-tag" :title="title">
    <b>{{ m }}</b>
    <template v-for="(t, i) in tokens" :key="i">
      <wbr v-if="t === null">
      <template v-else>{{ t }}</template>
    </template>
    <i v-if="svc === 9998">:9998</i>
  </span>
</template>
