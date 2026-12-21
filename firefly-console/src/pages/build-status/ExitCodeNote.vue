<script setup lang="ts">
// 退出码是怎么记录的：以 volcano/bootstrap.sh 和 InvocationResultEvaluator 为准（静态页的 exitCodeNoteHtml）
import Icon from '../../components/Icon.vue'

defineProps<{ open: boolean }>()
const emit = defineEmits<{ toggle: [open: boolean] }>()
</script>

<template>
  <details
    class="more-info xc-note"
    data-det="exit"
    :open="open"
    @toggle="emit('toggle', ($event.target as HTMLDetailsElement).open)"
  >
    <summary><Icon name="chevR" />退出码是怎么记录的</summary>
    <ul>
      <li><code>0</code>：部署成功。</li>
      <li><code>201</code>–<code>206</code>：部署引导脚本自己的失败，依次记成 VOLCANO_DEPLOY_LOCKED、TOOL_MISSING、DOWNLOAD_FAILED、VERIFY_FAILED、PREPARE_FAILED 和 COMMAND_TIMEOUT（都以 VOLCANO_DEPLOY_ 开头）。</li>
      <li>你的部署脚本以 <code>200</code>–<code>210</code> 退出时，为了不和这些保留码混在一起，统一记成 <code>210</code>（<code>VOLCANO_DEPLOY_SCRIPT_FAILED</code>）；原始退出码还在输出最后的 <code>firefly: deploy script exited with N</code> 里。</li>
      <li>其他非 0 退出码原样记录，比如 <code>3</code>。脚本失败后，实例上的 current 会切回上一个版本。</li>
    </ul>
  </details>
</template>
