<script setup lang="ts">
// 带高亮的 JSON（静态页的 jsonHtml；fold 时是新建流水线、触发页请求预览用的 pnxJsonHtml）。放在 <pre class="code"> 里用：
// <pre class="code"><JsonHtml :value="obj" /></pre>。先把 JSON 切成词再显示，字符串里的引号不会打乱高亮。
// 普通模式下以“_”开头的键不显示（模拟用的内部字段）；fold 模式下 64 位的 uuid 和 36 位的 repositoryId、subscriptionId
// 在 full 为 false 时折叠成前 8 位加省略号，悬停看完整的值
import { computed } from 'vue'

const props = withDefaults(defineProps<{ value: unknown; fold?: boolean; full?: boolean }>(), { fold: false, full: false })

const PNX_FOLD: Record<string, number> = { '"uuid"': 66, '"repositoryId"': 38, '"subscriptionId"': 38 }
type Tok =
  | { t: 'text'; v: string }
  | { t: 'k'; v: string }
  | { t: 's'; lines: string[] }
  | { t: 'fold'; v: string; title: string }
  | { t: 'b' | 'n'; v: string }
// JSON 里的长字符串（部署脚本、命令输出）按转义的 \n 分成几段，每段是一个整体：放不下时优先在原来的换行处折行
const strLines = (str: string): string[] => str.split(/(?<=(?<!\\)\\n)/)
const tokens = computed(() => {
  const s = props.fold ? JSON.stringify(props.value, null, 2) : JSON.stringify(props.value, (k, v) => (k && k[0] === '_' ? undefined : v), 2)
  const out: Tok[] = []
  // 相邻的文字合成一段（比如键后面的冒号和空格），和静态页拼出来的 HTML 的文字节点一一对应
  const text = (v: string) => { const prev = out[out.length - 1]; if (prev && prev.t === 'text') prev.v += v; else out.push({ t: 'text', v }) }
  const re = /("(?:\\.|[^"\\])*")(\s*:)?|\b(?:true|false|null)\b|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|[&<>]/g
  let last = 0, lastKey = ''
  for (let m = re.exec(s); m; m = re.exec(s)) {
    if (m.index > last) text(s.slice(last, m.index))
    last = m.index + m[0].length
    const [whole, str, colon] = m
    if (str) {
      if (colon) { lastKey = str; out.push({ t: 'k', v: str }); text(colon) }
      else if (props.fold && !props.full && PNX_FOLD[lastKey] === str.length) out.push({ t: 'fold', v: `"${str.slice(1, 9)}…"`, title: str.slice(1, -1) })
      else out.push({ t: 's', lines: strLines(str) })
    } else if (whole === '&' || whole === '<' || whole === '>') text(whole)
    else if (/^[tfn]/.test(whole)) out.push({ t: 'b', v: whole })
    else out.push({ t: 'n', v: whole })
  }
  if (last < s.length) text(s.slice(last))
  return out
})
</script>

<template>
  <template v-for="(tk, i) in tokens" :key="i">
    <template v-if="tk.t === 'text'">{{ tk.v }}</template>
    <span v-else-if="tk.t === 'k'" class="j-k">{{ tk.v }}</span>
    <span v-else-if="tk.t === 's'" class="j-s">
      <template v-if="tk.lines.length > 1">
        <span v-for="(l, k) in tk.lines" :key="k" class="js-l">{{ l }}</span>
      </template>
      <template v-else>{{ tk.lines[0] }}</template>
    </span>
    <span v-else-if="tk.t === 'fold'" class="j-s pnx-fold" :title="tk.title">{{ tk.v }}</span>
    <span v-else :class="'j-' + tk.t">{{ tk.v }}</span>
  </template>
</template>
