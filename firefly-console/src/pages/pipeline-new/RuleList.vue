<script setup lang="ts">
// 规则清单（静态页的 checksHtml）：每条规则满足时打勾，不满足时打叉并给出“N 处，去修改”（点击由页面处理），
// 这次用不到的标成灰色。页面每次 sync 都整组重新创建（静态页每次都重画这一块）
import Icon from '../../components/Icon.vue'
import { codeParts, type PnxRule } from './pnx'

defineProps<{ rules: PnxRule[] }>()
const stOf = (r: PnxRule): 'bad' | 'na' | 'ok' => (r.bad.length ? 'bad' : r.na ? 'na' : 'ok')
const SR = { ok: '（已满足）', bad: '（未满足）', na: '（这次用不到）' }
</script>

<template>
  <li v-for="(r, i) in rules" :key="i" :class="'pnx-ck ' + stOf(r)">
    <span class="pnx-ck-i" aria-hidden="true">
      <Icon v-if="stOf(r) === 'ok'" name="check" />
      <Icon v-else-if="stOf(r) === 'bad'" name="x" />
    </span>
    <span class="pnx-ck-t">
      <template v-for="(p, pi) in codeParts(r.t)" :key="pi">
        <code v-if="pi % 2">{{ p }}</code>
        <template v-else-if="p">{{ p }}</template>
      </template>
      <span v-if="stOf(r) === 'na'" class="pnx-ck-na">这次用不到</span>
      <button v-if="stOf(r) === 'bad'" type="button" class="pnx-ck-go" :data-pnx-fix="r.bad[0]">{{ r.bad.length }} 处，去修改</button>
      <span class="sr">{{ SR[stOf(r)] }}</span>
    </span>
  </li>
</template>
