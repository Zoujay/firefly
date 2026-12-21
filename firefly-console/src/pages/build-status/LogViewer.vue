<script setup lang="ts">
// 部署输出和部署脚本的查看器（静态页的 logViewerHtml 和它的 [data-lgv] 点击处理）：工具条上的按钮只改这一块的样式，
// 不重新渲染页面，滚动位置也不会丢。换行和展开的选择记在 LOG_PREF 里，生成查看器时沿用：页面上的查看器在页面每次重画时
// 重新生成，对话框里的在打开对话框时生成
import { computed, nextTick, reactive, ref } from 'vue'
import CopyButton from '../../components/CopyButton.vue'
import Icon from '../../components/Icon.vue'
import type { IconName } from '../../lib/icons'
import { LOG_PREF } from './state'

const props = withDefaults(defineProps<{
  // 输出；null 时显示 empty 那句说明
  text: string | null
  id?: string
  title?: string
  icon?: IconName
  meta?: string
  // 没有输出时的说明；dots 是说明后面跳动的省略号（命令还在运行）
  empty?: string
  dots?: boolean
  // 不按内容给行着色（部署脚本）
  plain?: boolean
  // 超过 LOG_FOLD_LINES 行时折起中间；部署脚本不折
  fold?: boolean
  cls?: string
  label?: string
}>(), { id: undefined, title: 'output', icon: 'terminal', meta: '', empty: '', dots: false, plain: false, fold: true, cls: '', label: '部署输出' })

// 输出超过 LOG_FOLD_LINES 行时默认折起中间：留开头几行交代背景，留最后几行（失败的原因通常在最后）
const LOG_FOLD_LINES = 12, LOG_HEAD = 3, LOG_TAIL = 8
// 一行输出怎么着色：部署成功的标记、firefly 自己的提示、可疑的行（标红）
function logLineClass(l: string): string {
  if (/^firefly: deployed/.test(l)) return 'ok'
  if (/^firefly: /.test(l)) return /exited|another deployment|not found|failed|mismatch|cannot|no time/.test(l) ? 'er' : 'ff'
  return /curl: \(|FAILED|Failed|health check failed|ERROR|Exception|status=\d+\/FAILURE/.test(l) ? 'er' : ''
}

const lines = computed(() => (props.text == null ? [] : props.text.replace(/\n$/, '').split('\n')))
const long = computed(() => props.fold && lines.value.length > LOG_FOLD_LINES)
// 换行和展开：生成时取 LOG_PREF，之后只由这一块的按钮改
const st = reactive({ wrap: LOG_PREF.wrap, full: LOG_PREF.full })
const full = computed(() => !long.value || st.full)
const from = LOG_HEAD
const to = computed(() => lines.value.length - LOG_TAIL)
const lineCls = (l: string): string => (props.plain ? '' : logLineClass(l))
// 折起来的那几行里有几行标红
const red = computed(() => (long.value ? lines.value.slice(from, to.value).filter((l) => lineCls(l) === 'er').length : 0))

const box = ref<HTMLElement | null>(null)
const hb = ref<HTMLButtonElement | null>(null)
function toggleWrap(): void {
  st.wrap = !st.wrap
  LOG_PREF.wrap = st.wrap
}
// 展开全部 / 收起；折叠提示那一行和工具条上的按钮作用一样
async function toggleFull(fromGap: boolean): Promise<void> {
  st.full = !full.value
  LOG_PREF.full = st.full
  if (!st.full) {
    await nextTick()
    box.value?.scrollIntoView({ block: 'nearest' })
  } else if (fromGap && hb.value) {
    // 点的是折叠提示：它展开后就不见了，焦点交给工具条上的“收起”
    hb.value.focus({ preventScroll: true })
  }
}
</script>

<template>
  <div v-if="text == null" class="lgv" :id="id">
    <div class="lgv-head">
      <Icon :name="icon" />
      <span class="t">{{ title }}</span>
      <span class="lgv-meta">{{ meta }}</span>
      <span class="lgv-tools"></span>
    </div>
    <div class="log-empty">{{ empty }}<span v-if="dots" class="dots"></span></div>
  </div>
  <div v-else ref="box" :class="['lgv', { nowrap: !st.wrap, full }, cls]" :id="id" :data-lines="lines.length">
    <div class="lgv-head">
      <Icon :name="icon" />
      <span class="t">{{ title }}</span>
      <span class="lgv-meta">{{ meta }}</span>
      <span class="lgv-tools">
        <button
          type="button"
          class="btn sm"
          data-lgv="wrap"
          :aria-pressed="st.wrap"
          title="长行折到下一行；关掉后可以横向滚动"
          @click="toggleWrap"
        ><Icon name="wrapLines" />自动换行</button>
        <button
          v-if="long"
          ref="hb"
          type="button"
          class="btn sm"
          data-lgv="full"
          :aria-expanded="full"
          @click="toggleFull(false)"
        ><Icon :name="full ? 'fold' : 'unfold'" />{{ full ? '收起' : `展开全部 ${lines.length} 行` }}</button>
        <CopyButton :text="text" />
      </span>
    </div>
    <pre class="lgv-body" tabindex="0" :aria-label="label"><template v-for="(l, i) in lines" :key="i"><span v-if="long && i === from" class="ll lgv-gap"><span class="ln">⋯</span><span class="lt"><button type="button" class="lgv-gapb" data-lgv="full" @click="toggleFull(true)">第 {{ from + 1 }}–{{ to }} 行折起来了（{{ to - from }} 行{{ red ? `，其中 ${red} 行标红` : '' }}），点这里展开</button></span></span><span :class="['ll', lineCls(l), { 'lgv-mid': long && i >= from && i < to }]"><span class="ln">{{ i + 1 }}</span><span class="lt">{{ l || ' ' }}</span></span></template></pre>
  </div>
</template>
