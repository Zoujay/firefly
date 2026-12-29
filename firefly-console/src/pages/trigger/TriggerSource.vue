<script setup lang="ts">
// 这条流水线自己的触发源（静态页的 sourceHtml）：制品库来源说明从哪个库、哪个上传名里选（库名、类型和可选的个数取自可选制品接口的响应）；
// GitHub 和旧版来源手动触发都不需要输入。打开页面时画一次，之后不变
import type { PipelineDetail } from '../../api/pipeline'
import Icon from '../../components/Icon.vue'
import TypeBadge from '../../components/TypeBadge.vue'
import { ORIGIN_ICON } from '../../lib/constants'
import type { SelState } from './data'

const props = defineProps<{ p: PipelineDetail; sel: SelState | null }>()
const p = props.p
const o = p.triggerOrigin
// 读到的可选制品（第 1 页）；制品库已经删除（gone），或者读不到（error，这时不知道库名和类型，显示 repositoryId 的前 8 位）
const list = props.sel && props.sel.kind === 'list' ? props.sel.page : null
const gone = !!props.sel && props.sel.kind === 'gone'
const repoId = p.triggerOrigin === 'ARTIFACT' ? p.originInfo.repositoryId : ''
const uploadName = p.triggerOrigin === 'ARTIFACT' ? p.originInfo.uploadName : ''
</script>

<template>
  <div class="tgx-head">
    <span :class="'pl-ico o-' + o">
      <Icon :name="ORIGIN_ICON[o]" />
    </span>
    <div style="min-width:0;flex:1">
      <div class="tgx-src-t">
        <template v-if="o === 'ARTIFACT' && list">制品库 <a class="mono" :href="`#/repositories/${list.repository.id}`">{{ list.repository.name }}</a><TypeBadge :t="list.repository.type" /></template>
        <template v-else-if="o === 'ARTIFACT' && gone">制品库（已删除）</template>
        <template v-else-if="o === 'ARTIFACT'">制品库 <a class="mono" :href="`#/repositories/${repoId}`">{{ repoId.slice(0, 8) }}…</a></template>
        <template v-else-if="o === 'GITHUB'">GitHub</template>
        <template v-else>Volcano<span class="pill legacy">旧版来源</span></template>
        <span class="mono t2 tgx-src-o">triggerOrigin = {{ o }}</span>
      </div>
      <p v-if="o === 'ARTIFACT' && list && uploadName" class="tgx-sub">只能选上传名为 <code>{{ uploadName }}</code>{{ ` 的最近 ${list.selectableLimit} 个制品 · 只能手动触发` }}</p>
      <p v-else-if="o === 'ARTIFACT' && list" class="tgx-sub">{{ `只能选库里最近上传的 ${list.selectableLimit} 个制品 · 只能手动触发` }}</p>
      <p v-else-if="o === 'ARTIFACT' && gone" class="tgx-sub"><span class="bad-t" style="margin-left:0">ARTIFACT_REPOSITORY_NOT_FOUND</span> · 这条流水线不能再触发</p>
      <p v-else-if="o === 'ARTIFACT' && uploadName" class="tgx-sub">只能选上传名为 <code>{{ uploadName }}</code> 的制品 · 只能手动触发</p>
      <p v-else-if="o === 'ARTIFACT'" class="tgx-sub">只能选库里最近上传的制品 · 只能手动触发</p>
      <p v-else-if="o === 'GITHUB' && p.triggerMode !== 'AUTOMATIC'" class="tgx-sub">只手动触发</p>
      <p v-else-if="o === 'GITHUB'" class="tgx-sub">{{ p.triggerMatch === 'PREFIX' ? '分支前缀 ' : '分支 ' }}<code>{{ p.branchPattern }}</code>{{ (p.triggerMatch === 'PREFIX' ? '' : '（精确匹配）') + '自动触发 · 也可以在这里手动触发一次' }}</p>
      <p v-else class="tgx-sub">只能手动触发 · 新建流水线已经不能再选这个来源</p>
    </div>
  </div>
</template>
