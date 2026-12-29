<script setup lang="ts">
// 右侧的上传预览（静态页的 sideHtml()，画在 #up-side 里）：将会生成的制品名、对象路径和等价的 curl 命令（经过控制台自己的源，
// 和页面上传走同一个代理）。每次 draw() 和输入时的 refreshLive() 都整块重建；按需读的数据回来时内容变了才重建
import ApiTag from '../../components/ApiTag.vue'
import CmdBlock from '../../components/CmdBlock.vue'
import FileName from '../../components/FileName.vue'
import ObjectPath from '../../components/ObjectPath.vue'
import SnapBadge from '../../components/SnapBadge.vue'
import type { SideView } from './controller'

defineProps<{ v: SideView }>()
</script>

<template>
  <h2 class="card-title">将会生成</h2>
  <div class="big-name" style="margin-top:10px">
    <FileName v-if="v.res" :name="v.res.artifactName" :upload-name="v.res.uploadName" />
    <span v-else class="dim">{{ '<上传名>-<版本>' + (v.extHint ? '.<扩展名>' : '') }}</span>
  </div>
  <div v-if="v.res" class="row" style="gap:6px;margin-top:8px">
    <SnapBadge v-if="v.res.snapshot" :a="v.res" />
    <span v-else class="rel">正式版本</span>
    <span class="pill">上传名 <span class="mono">{{ v.res.uploadName }}</span></span>
    <span v-if="v.res.ext" class="pill">扩展名 <span class="mono">{{ v.res.ext }}</span></span>
  </div>
  <div class="divider"></div>
  <h3 class="mini-title">对象路径</h3>
  <div class="path" style="margin-top:6px">
    <ObjectPath :bucket="v.bucket" :repo-name="v.repoName" :artifact-name="v.res ? v.res.artifactName : ''" />
  </div>
  <div class="divider"></div>
  <h3 class="mini-title">用命令行上传 <ApiTag m="PUT" path="…/uploads/{version}/{fileName}" :svc="9998" /></h3>
  <div style="margin-top:8px">
    <CmdBlock :text="v.cmd" />
  </div>
  <p v-if="v.sha" class="help" style="margin-top:8px">请求体是文件本身，不是 multipart。已经带上本地算出的 X-Firefly-Sha256。同时最多 4 个上传，第 5 个会收到 429。</p>
  <p v-else class="help" style="margin-top:8px">请求体是文件本身，不是 multipart。可以加 <code>-H "X-Firefly-Sha256: &lt;64 位小写十六进制&gt;"</code> 让服务端核对内容。同时最多 4 个上传，第 5 个会收到 429。</p>
</template>
