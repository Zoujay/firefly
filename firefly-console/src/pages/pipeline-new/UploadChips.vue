<script setup lang="ts">
// 上传名按钮（静态页的 uploadChips）：选中的制品库里已有的上传名，点一下填进输入框（点击由页面处理）。
// 换制品库、重画触发源时整组重新创建，库里有哪些上传名在创建时取一次
import { artifactsOf, repoById } from '../../mock/derived'
import { usePnx } from './ctx'

const { F } = usePnx()
const repo = repoById(F.artifact.repositoryId)
const names = repo ? [...new Set(artifactsOf(repo).map((a) => a.uploadName))] : []
</script>

<template>
  <template v-if="names.length">
    <span class="help">库里已有：</span>
    <button
      v-for="n in names"
      :key="n"
      type="button"
      class="chip mono"
      :data-upload-name="n"
      :aria-pressed="n === F.artifact.uploadName"
    >{{ n }}</button>
  </template>
  <span v-else class="help">这个库里还没有制品。</span>
</template>
