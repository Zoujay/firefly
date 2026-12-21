<script setup lang="ts">
// 上传制品（静态页的 pageUpload）：选一个制品库，拖入文件，填上版本；制品名自动推导，上传前就能知道会新建、覆盖还是冲突。
// 上传本身是模拟的：文件只在本页读取，进度条走完后把制品登记进模拟数据。
// 和静态页一样，页面只在自己的事件里重画，不跟着模拟数据刷新：状态和重画的细节见 upload/controller.ts
import { onBeforeUnmount, provide, ref } from 'vue'
import ApiTag from '../components/ApiTag.vue'
import { apiRef, usePage } from '../shell/page'
import { createUpload, UPLOAD_KEY } from './upload/controller'
import UploadDone from './upload/UploadDone.vue'
import UploadRules from './upload/UploadRules.vue'
import UploadSide from './upload/UploadSide.vue'
import UploadSteps from './upload/UploadSteps.vue'

const { query } = usePage(() => ({
  title: '上传制品', nav: 'upload', crumbs: [['制品库', '#/repositories'], ['上传制品']], wide: true,
  api: { level: 'partial', title: '上传制品', uses: [[apiRef('PUT', '/api/artifacts/repositories/{repositoryId}/uploads/{version}/{fileName}', 9998), '请求体就是文件本身，201 新建、200 覆盖 SNAPSHOT；可选请求头 X-Firefly-Sha256'], [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}', 9998), '上传前预判：404 是新制品，SNAPSHOT 会被覆盖，正式版本会 409'], [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts?uploadName=', 9998), '这个上传名已有的版本，用来给出版本建议']], missing: ['接口为 curl -T 设计：浏览器要自己把 fileName 拼进 URL，要有进度得用 XMLHttpRequest', '没有断点续传、分片上传或进度查询；取消只是中断请求', '没有接口返回命名规则，页面按 ArtifactNaming 写死', '提前拒绝时服务端不读请求体，超过约 2 MiB 的文件浏览器可能只看到网络错误，所以要先在页面上校验', '在浏览器里算 SHA-256 要把整个文件读进内存；自定义请求头还会触发跨源预检', '跨源 PUT 会先发预检，没有 CORS 时被 403 拒绝，需要同源代理', '没有身份认证，能打开页面的人都能上传'] },
}))

// ?repository=（库的编号、id 或名字）和 ?uploadName= 在打开页面时读一次
const split = ref<HTMLElement | null>(null)
const up = createUpload(query.value, split)
provide(UPLOAD_KEY, up)
const { gen, main, live, side, rule } = up
onBeforeUnmount(up.unmount)
</script>

<template>
  <header class="ph">
    <div class="ph-eyebrow">制品库</div>
    <h1 class="ph-title">上传制品 <ApiTag m="PUT" path="/api/artifacts/repositories/{id}/uploads/{version}/{fileName}" :svc="9998" /></h1>
    <p class="ph-lede">选一个制品库，拖入文件，填上版本。制品名按 <span class="mono">上传名-版本.扩展名</span> 自动推导，上传前就能知道会新建、覆盖还是冲突。</p>
  </header>
  <div ref="split" class="ux-split">
    <div id="up-main">
      <UploadDone v-if="main.kind === 'done'" :key="gen.draw" :v="main.v" />
      <UploadSteps v-else :key="gen.draw" :d="main.d" :l="live" :live-gen="gen.live" />
    </div>
    <aside id="up-side" class="card pad ux-side" aria-label="上传预览">
      <UploadSide :key="gen.live" :v="side" />
    </aside>
    <div id="up-rules">
      <UploadRules :key="gen.rules" :t="rule" />
    </div>
  </div>
</template>
