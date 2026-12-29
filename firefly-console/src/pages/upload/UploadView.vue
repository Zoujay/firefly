<script setup lang="ts">
// 上传制品页面读到数据之后的内容（静态页 pageUpload 的 html）：页头和 .ux-split 里的三块（#up-main、#up-side、#up-rules）。
// 状态、重画和事件处理在 controller.ts；data 是 UploadPage.vue 打开页面时读到的（load.ts）。
// 一个制品库也没有时，#up-main 里是“还没有制品库”和去新建的按钮
import { onBeforeUnmount, provide, ref } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import { createUpload, UPLOAD_KEY } from './controller'
import type { UploadData } from './load'
import UploadDone from './UploadDone.vue'
import UploadRules from './UploadRules.vue'
import UploadSide from './UploadSide.vue'
import UploadSteps from './UploadSteps.vue'

const props = defineProps<{ data: UploadData }>()
const split = ref<HTMLElement | null>(null)
const up = createUpload(props.data, split)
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
      <div v-else-if="main.kind === 'empty'" :key="gen.draw" class="card empty">
        <div class="em-ico">
          <Icon name="repo" />
        </div>
        <h3>还没有制品库</h3>
        <p>先建一个制品库，再回来上传。</p>
        <div class="row">
          <a class="btn primary" href="#/repositories/new"><Icon name="plus" />新建制品库</a>
        </div>
      </div>
      <UploadSteps v-else :key="gen.draw" :d="main.d" :l="live" :gen="gen" />
    </div>
    <aside id="up-side" class="card pad ux-side" aria-label="上传预览">
      <UploadSide :key="gen.side" :v="side" />
    </aside>
    <div id="up-rules">
      <UploadRules :key="gen.rules" :t="rule" />
    </div>
  </div>
</template>
