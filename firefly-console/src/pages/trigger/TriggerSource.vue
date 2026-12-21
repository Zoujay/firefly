<script setup lang="ts">
// 这条流水线自己的触发源（静态页的 sourceHtml）：制品库来源说明从哪个库、哪个上传名里选；GitHub 和旧版来源手动触发都不需要输入。
// 打开页面时画一次，之后不变
import Icon from '../../components/Icon.vue'
import TypeBadge from '../../components/TypeBadge.vue'
import { ORIGIN_ICON } from '../../mock/constants'
import { repoById, selectableFor } from '../../mock/derived'
import type { Pipeline } from '../../mock/types'

const props = defineProps<{ p: Pipeline }>()
const p = props.p
const o = p.triggerOrigin
const repo = p.triggerOrigin === 'ARTIFACT' ? repoById(p.originInfo.repositoryId) : undefined
const uploadName = p.triggerOrigin === 'ARTIFACT' ? p.originInfo.uploadName : ''
const limit = p.triggerOrigin === 'ARTIFACT' && repo ? selectableFor(p).selectableLimit : 0
</script>

<template>
  <div class="tgx-head">
    <span :class="'pl-ico o-' + o">
      <Icon :name="ORIGIN_ICON[o]" />
    </span>
    <div style="min-width:0;flex:1">
      <div class="tgx-src-t">
        <template v-if="o === 'ARTIFACT' && repo">制品库 <a class="mono" :href="`#/repositories/${repo.seq}`">{{ repo.name }}</a><TypeBadge :t="repo.type" /></template>
        <template v-else-if="o === 'ARTIFACT'">制品库（已删除）</template>
        <template v-else-if="o === 'GITHUB'">GitHub</template>
        <template v-else>Volcano<span class="pill legacy">旧版来源</span></template>
        <span class="mono t2 tgx-src-o">triggerOrigin = {{ o }}</span>
      </div>
      <p v-if="o === 'ARTIFACT' && repo && uploadName" class="tgx-sub">只能选上传名为 <code>{{ uploadName }}</code>{{ ` 的最近 ${limit} 个制品 · 只能手动触发` }}</p>
      <p v-else-if="o === 'ARTIFACT' && repo" class="tgx-sub">{{ `只能选库里最近上传的 ${limit} 个制品 · 只能手动触发` }}</p>
      <p v-else-if="o === 'ARTIFACT'" class="tgx-sub"><span class="bad-t" style="margin-left:0">ARTIFACT_REPOSITORY_NOT_FOUND</span> · 这条流水线不能再触发</p>
      <p v-else-if="o === 'GITHUB' && p.triggerMode !== 'AUTOMATIC'" class="tgx-sub">只手动触发</p>
      <p v-else-if="o === 'GITHUB'" class="tgx-sub">{{ p.triggerMatch === 'PREFIX' ? '分支前缀 ' : '分支 ' }}<code>{{ p.branchPattern }}</code>{{ (p.triggerMatch === 'PREFIX' ? '' : '（精确匹配）') + '自动触发 · 也可以在这里手动触发一次' }}</p>
      <p v-else class="tgx-sub">只能手动触发 · 新建流水线已经不能再选这个来源</p>
    </div>
  </div>
</template>
