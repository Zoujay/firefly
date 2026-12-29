<script setup lang="ts">
// 上传名按钮（静态页的 uploadChips）：选中的制品库里已有的上传名（最近上传的 100 个制品里的），点一下填进输入框（点击由页面处理）。
// 换制品库、重画触发源、这个库的制品读到了时整组重新创建，上传名在创建时从页面读到的数据里取一次（见 pnx.ts 的 uploadNamesOf）；
// 还说不出来时（制品还没读到、没读到，制品库列表没读到，或者选的库不在列表里）什么也不显示
import { usePnx } from './ctx'
import { uploadNamesOf } from './pnx'

const { F } = usePnx()
const names = uploadNamesOf(F.artifact.repositoryId)
</script>

<template>
  <template v-if="names && names.length">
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
  <span v-else-if="names" class="help">这个库里还没有制品。</span>
</template>
