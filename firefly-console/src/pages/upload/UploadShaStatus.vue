<script setup lang="ts">
// 本地 SHA-256 的状态（静态页的 shaStatus()，画在 #up-shav 里）：没选文件、没勾选、正在计算、出错，或者算出的值和说明；
// 这次是覆盖 SNAPSHOT 时再提醒：校验不一致时 TOS 里的对象已经被替换，索引还是旧值。每次 refreshLive() 都整块重建
import CopyBtn from '../../components/CopyBtn.vue'
import type { ShaView } from './controller'

defineProps<{ v: ShaView }>()
</script>

<template>
  <p v-if="!v.hasFile" class="help">可选。选好文件后才能勾选。</p>
  <p v-else-if="!v.on" class="help">可选。要把整个文件读进内存；服务端会拿它核对收到的内容，不一致返回 400 ARTIFACT_CHECKSUM_MISMATCH。这时对象已经写进 TOS：新制品不会登记；覆盖 SNAPSHOT 时对象已经被替换、索引还是旧值，重新上传成功之前部署它会以 ARTIFACT_OBJECT_CHANGED 失败。</p>
  <p v-else-if="v.state === 'busy'" class="help"><span class="ux-spin" aria-hidden="true"></span>正在读取文件并计算 SHA-256…</p>
  <p v-else-if="v.state === 'error'" class="err">{{ v.err }}</p>
  <template v-else-if="v.state === 'done'">
    <div class="ux-hexrow">
      <span class="ux-hk">X-Firefly-Sha256:</span>
      <span class="ux-hex">{{ v.hex }}</span>
      <CopyBtn :text="v.hex" label="复制 SHA-256" />
    </div>
    <p class="help">{{ (/^[0-9a-f]{64}$/.test(v.hex) ? '64 位小写十六进制，会作为请求头发送。' : '') + (v.subtle ? '用浏览器的 crypto.subtle 在本地算出。' : '这个页面不是安全上下文，浏览器没有提供 crypto.subtle，改用页面里的实现在本地计算，结果相同。') + (v.mock ? '示例文件没有真实内容，这里算的是一段演示数据。' : '') }}</p>
    <p v-if="v.over" class="help"><span class="warn-t" style="white-space:normal">这次会覆盖 SNAPSHOT：</span>如果服务端算出的值和这个不一致，TOS 里的对象已经被替换，但索引还是旧的大小和 SHA-256，这个 SNAPSHOT 在重新上传成功之前部署会失败（ARTIFACT_OBJECT_CHANGED）。</p>
  </template>
</template>
