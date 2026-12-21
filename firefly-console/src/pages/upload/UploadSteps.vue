<script setup lang="ts">
// 表单阶段的四个步骤（静态页 draw() 画在 #up-main 里的 ol.ux-steps）。整块随每次 draw() 重新创建（父组件按重画的代数换 key）；
// d 是 draw() 时的样子，l 是 refreshLive() 每次更新的部分，liveGen（refreshLive() 的代数）变了就重建版本建议、三种结果和 SHA-256 状态这几块
import { ref } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import BytesText from '../../components/BytesText.vue'
import Icon from '../../components/Icon.vue'
import TypeBadge from '../../components/TypeBadge.vue'
import { fmtSize } from '../../lib/format'
import { TYPE_ACCEPT } from '../../mock/constants'
import { useUploadCtl, type LiveView, type StepsDraw } from './controller'
import UploadOutcomes from './UploadOutcomes.vue'
import UploadShaStatus from './UploadShaStatus.vue'
import UploadVersionChips from './UploadVersionChips.vue'
import UpStep from './UpStep.vue'

defineProps<{ d: StepsDraw; l: LiveView; liveGen: number }>()
const up = useUploadCtl()
const prog = up.prog
const fileInput = ref<HTMLInputElement | null>(null)
// 拖着文件经过拖放区时高亮（.over）；拖放区随重画重建，高亮也就没了
const over = ref(false)

const val = (e: Event): string => (e.target as HTMLInputElement).value
// 点拖放区，或者焦点在它上面时按回车、空格：打开选择文件的对话框
function pick(): void {
  if (fileInput.value) fileInput.value.click()
}
function onDropKey(e: KeyboardEvent): void {
  if ((e.target as HTMLElement).id === 'up-drop' && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); pick() }
}
function onDragOver(e: DragEvent): void {
  e.preventDefault()
  over.value = true
}
function onDragLeave(e: DragEvent): void {
  e.preventDefault()
  over.value = false
}
function onDrop(e: DragEvent): void {
  e.preventDefault()
  over.value = false
  const f = e.dataTransfer && e.dataTransfer.files[0]
  if (f) up.setFile(f)
}
function onFileInput(e: Event): void {
  const t = e.target as HTMLInputElement
  if (t.files && t.files[0]) up.setFile(t.files[0])
}
</script>

<template>
  <ol class="ux-steps" aria-label="上传步骤">
    <UpStep :n="1" :s="l.S[0]" title="放到哪个制品库" :inert="d.uploading">
      <template #sub>每个库只接受一种类型的文件。</template>
      <div class="choices c2" role="radiogroup" aria-label="制品库">
        <label v-for="r in d.repos" :key="r.seq" class="choice">
          <input type="radio" name="up-repo" :value="r.seq" :checked="r.checked" @change="up.onRepo(val($event))">
          <span class="radio-dot" aria-hidden="true"></span>
          <span style="min-width:0">
            <span class="ch-t">
              <span class="mono">{{ r.name }}</span>
              <TypeBadge :t="r.type" />
            </span>
            <span class="ch-d">{{ TYPE_ACCEPT[r.type] }} · {{ r.count }} 个制品</span>
          </span>
        </label>
      </div>
    </UpStep>
    <UpStep :n="2" :s="l.S[1]" title="选择文件" :inert="d.uploading">
      <template #sub>
        <template v-if="d.hint">要上传 <span class="mono">{{ d.hint }}</span> 的新版本？选一个同名的文件就行。</template>
        <template v-else>制品名会根据文件名和版本自动推导。</template>
      </template>
      <template v-if="!d.file">
        <div
          id="up-drop"
          :class="['drop', { over }]"
          tabindex="0"
          role="button"
          aria-label="选择或拖入文件"
          @click="pick"
          @keydown="onDropKey"
          @dragenter="onDragOver"
          @dragover="onDragOver"
          @dragleave="onDragLeave"
          @drop="onDrop"
        >
          <span class="d-ico">
            <Icon name="upload" />
          </span>
          <span class="d-t">把文件拖到这里，或者点一下选择</span>
          <span class="d-s">{{ d.dropRepo }} · 最大 1 GiB · 文件只在本页读取，不会真的上传</span>
        </div>
        <p class="help" style="margin-top:10px">手边没有合适的文件？<button type="button" class="linkish" data-act="sample" @click="up.sample()">用一个示例文件试试</button></p>
      </template>
      <template v-else>
        <div class="file-card">
          <span class="f-ico">
            <Icon name="file" />
          </span>
          <div style="min-width:0;flex:1">
            <div class="li-title">
              <span class="fname-1">{{ d.file.name }}</span>
              <span v-if="d.file.mock" class="pill">示例</span>
            </div>
            <div class="li-line">{{ fmtSize(d.file.size) }} · <BytesText :n="d.file.size" /> <template v-if="d.golang"><span v-if="d.elf === null" class="t2">正在检查 ELF 头…</span><span v-else-if="d.elf" class="ok-t"><Icon name="check" />ELF 头正确</span><span v-else class="bad-t"><Icon name="x" />不是 ELF 文件</span></template></div>
          </div>
          <button type="button" class="btn sm ghost" data-act="clear-file" @click="up.clearFile()"><Icon name="x" />换一个</button>
        </div>
        <div class="field-foot" style="margin-top:6px">
          <span class="err">{{ d.errFile }}</span>
        </div>
        <div class="field" style="margin-top:12px">
          <label class="lbl" for="up-fn">文件名 <code>fileName</code><span class="opt">可以修改，只用来推导上传名和扩展名</span></label>
          <input
            id="up-fn"
            class="inp mono"
            data-f="fileName"
            :value.attr="d.fileName"
            autocomplete="off"
            spellcheck="false"
            :aria-invalid="l.fnInvalid ? 'true' : undefined"
            @input="up.onField('fileName', val($event))"
          >
          <div class="field-foot">
            <span class="err" data-err="fileName">{{ l.errFileName }}</span>
          </div>
          <div v-if="d.fixName" class="chips">
            <span class="help">可以改成</span>
            <button type="button" class="chip mono" :data-fix="d.fixName" @click="up.fix(d.fixName)">{{ d.fixName }}</button>
          </div>
        </div>
      </template>
      <input
        ref="fileInput"
        id="up-input"
        type="file"
        class="sr"
        tabindex="-1"
        aria-hidden="true"
        @change="onFileInput"
      >
    </UpStep>
    <UpStep :n="3" :s="l.S[2]" title="版本" :inert="d.uploading">
      <template #sub>SNAPSHOT 版本以大写的 -SNAPSHOT 结尾，可以被覆盖；其余都是正式版本。</template>
      <div class="field">
        <label class="lbl" for="up-ver">版本 <code>version</code></label>
        <input
          id="up-ver"
          class="inp mono"
          data-f="version"
          :value.attr="d.version"
          placeholder="例如 1.8.3 或 1.9.0-SNAPSHOT"
          autocomplete="off"
          spellcheck="false"
          :aria-invalid="l.verInvalid ? 'true' : undefined"
          @input="up.onField('version', val($event))"
        >
        <div class="field-foot">
          <span class="err" data-err="version">{{ l.errVersion }}</span>
        </div>
        <div id="up-vchips">
          <UploadVersionChips :key="liveGen" :v="l.vchips" />
        </div>
      </div>
      <UploadOutcomes :key="liveGen" :v="l.oc" />
    </UpStep>
    <UpStep :n="4" :s="l.S[3]" title="上传">
      <template #sub>浏览器用 PUT 把文件原样发过去；服务端完整写入之后才登记制品。</template>
      <div class="ux-sha">
        <label class="ux-shal">
          <input
            id="up-sha"
            type="checkbox"
            :checked="d.shaOn"
            :disabled="d.shaDisabled"
            @change="up.onSha(($event.target as HTMLInputElement).checked)"
          >
          <span>在本地计算 SHA-256，并随请求发送 <code>X-Firefly-Sha256</code> <ApiTag m="PUT" path="…/uploads/{version}/{fileName}" :svc="9998" note="可选请求头，64 位小写十六进制" /></span>
        </label>
        <div id="up-shav" class="ux-shav">
          <UploadShaStatus :key="liveGen" :v="l.sha" />
        </div>
      </div>
      <div v-if="d.uploading" class="ux-go">
        <div class="ux-prog">
          <div class="row" style="justify-content:space-between;font-size:13px">
            <span>正在上传 <span class="mono">{{ d.progName }}</span></span>
            <span id="up-pct" class="num">{{ prog.pct }}</span>
          </div>
          <div class="prog" style="margin-top:8px">
            <span id="up-bar" :style="{ width: prog.width }"></span>
          </div>
          <p id="up-speed" class="help" style="margin-top:6px">{{ prog.speed }}</p>
        </div>
        <button type="button" class="btn lg" data-act="cancel" @click="up.cancel()"><Icon name="x" />取消上传</button>
      </div>
      <div v-else class="ux-go">
        <p id="up-help" class="help">{{ l.help }}</p>
        <button type="button" class="btn primary lg" data-act="upload" :disabled="!l.ready" @click="up.upload()"><Icon name="upload" />上传</button>
      </div>
    </UpStep>
  </ol>
</template>
