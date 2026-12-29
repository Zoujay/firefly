<script setup lang="ts">
// 请求预览的内容（静态页的 pvBody，放在 #tgx-pv-b 里）：请求体 JSON，uuid 可以折叠或显示完整，复制时总是复制完整的 JSON
import Icon from '../../components/Icon.vue'
import JsonHtml from '../../components/JsonHtml.vue'
import type { PvView } from './view'

defineProps<{ v: PvView }>()
const emit = defineEmits<{ full: []; copy: [] }>()
</script>

<template>
  <div class="tgx-pv-tools">
    <span class="mono t2" style="font-size:12px;overflow-wrap:anywhere">POST /manual_trigger/pipeline（经同源代理转到 :9999）</span>
    <span class="spacer"></span>
    <button type="button" class="btn sm ghost" data-act="tgx-full" :aria-pressed="v.full" @click="emit('full')">{{ v.full ? '折叠 uuid' : '显示完整' }}</button>
    <button type="button" class="btn sm" data-act="tgx-copy" @click="emit('copy')"><Icon name="copy" />复制</button>
  </div>
  <pre class="code pnx-json" tabindex="0" aria-label="触发请求体 JSON"><JsonHtml :value="v.body" fold :full="v.full" /></pre>
  <p class="help" style="margin-top:8px"><template v-if="v.missing"><b>还没选制品：</b>现在发送会得到 400 <code>ARTIFACT_SELECTION_REQUIRED</code></template>{{ (v.missing ? '。' : '') + 'uuid 是这一次触发的 64 位标识，只校验不保存，每次都重新生成；' }}<code>triggerModel</code> 和 <code>triggerMatch</code> 必填但不会被使用，<code>triggerOrigin</code>{{ v.need ? ' 必须和流水线一致。' : ' 必须和流水线一致。这条流水线不发送 ' }}<code>triggerInput</code><template v-if="v.need"> 只能有 <code>artifactName</code> 一个键。成功时响应体是新执行的编号（一个裸数字）。</template><template v-else>。成功时响应体是新执行的编号（一个裸数字）。</template></p>
</template>
