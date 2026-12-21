<script setup lang="ts">
// 有制品的库为什么不能删除（静态页 explainRepoUndeletable 的正文）；n 是打开对话框时库里的制品数
import ApiTag from '../../components/ApiTag.vue'

defineProps<{ n: number }>()
</script>

<template>
  <p>库里还有 <b>{{ n }} 个制品</b>。服务端只允许删除空的制品库，否则返回 <code>409 ARTIFACT_REPOSITORY_NOT_EMPTY</code>。</p>
  <p>制品没有删除接口，所以上传过制品的库会一直保留下来。</p>
  <p class="help" style="margin-top:12px">页面在删除前先读一次这个库的制品数（只取一条，看 total），大于 0 时就不提供删除。<ApiTag m="GET" path="…/artifacts?size=1" :svc="9998" note="读 total" /></p>
</template>
