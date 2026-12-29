<script setup lang="ts">
// 上传制品（静态页的 pageUpload）：选一个制品库，拖入文件，填上版本；制品名自动推导，上传前先向制品库服务查这个制品名，
// 就能知道会新建、覆盖还是冲突。上传用 PUT 把文件原样发给制品库服务（firefly-artifact），服务端收全、写进 TOS 之后才登记制品。
// 打开页面时读制品库列表、每个库的制品数和流水线列表（upload/load.ts），读完才换掉骨架；制品库列表读不到时显示“暂时读不到数据”。
// 和静态页一样，页面不轮询，只在自己的事件里重画，别处的改动不会显示出来：内容在 upload/UploadView.vue，状态和重画的细节见 upload/controller.ts
import { attempt } from '../api/http'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import { apiRef, usePage, usePageSignal } from '../shell/page'
import { loadUpload } from './upload/load'
import UploadView from './upload/UploadView.vue'

const { query } = usePage(() => ({
  title: '上传制品', nav: 'upload', crumbs: [['制品库', '#/repositories'], ['上传制品']], wide: true,
  api: { level: 'partial', title: '上传制品', uses: [[apiRef('PUT', '/api/artifacts/repositories/{repositoryId}/uploads/{version}/{fileName}', 9998), '请求体就是文件本身，201 新建、200 覆盖 SNAPSHOT；可选请求头 X-Firefly-Sha256'], [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}', 9998), '上传前预判：404 是新制品，SNAPSHOT 会被覆盖，正式版本会 409'], [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts?uploadName=', 9998), '这个上传名已有的版本，用来给出版本建议'], [apiRef('GET', '/api/artifacts/repositories', 9998), '第 1 步可选的制品库'], [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts?size=1', 9998), '每个库的制品数，只看响应里的 total'], [apiRef('GET', '/api/pipelines', 9999), '上传完成后“用 … 部署”：从这个库选制品、能选到这个上传名的流水线']], missing: ['接口为 curl -T 设计：浏览器要自己把 fileName 拼进 URL，要有进度得用 XMLHttpRequest', '没有断点续传、分片上传或进度查询；取消只是中断请求', '没有接口返回命名规则，页面按 ArtifactNaming 写死', '在浏览器里算 SHA-256 要把整个文件读进内存', '没有身份认证，能打开页面的人都能上传'] },
}))

// ?repository=（制品库的 id）和 ?uploadName= 在打开页面时读一次
const signal = usePageSignal()
const r = await attempt(() => loadUpload(query.value, { signal }))
// 读数据的时候页面已经被离开了（signal 已经中止）：什么也不显示
const data = r.ok && !signal.aborted ? r.value : null
const err = !r.ok && !signal.aborted ? r.error : null
</script>

<template>
  <UploadView v-if="data" :data="data" />
  <ServiceErrorView v-else-if="err" :error="err" nav="upload" :crumbs="[['制品库', '#/repositories'], ['读不到数据']]" />
</template>
