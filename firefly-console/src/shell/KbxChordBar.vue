<script setup lang="ts">
// 按下 g 之后底部中间的提示条（#kx-chord），列出第二个键能去哪里；和静态页一样放在 body 的最后
import { KBX_GO, kbxChordOn } from './kbx'

const hint = Object.entries(KBX_GO).map(([k, v]) => `${k} ${v[2]}`).join(' · ')
</script>

<template>
  <Teleport to="body">
    <div v-if="kbxChordOn" class="kx-chord" id="kx-chord" role="status">
      <kbd class="kx-key">g</kbd>
      <span>再按：{{ hint }}</span>
    </div>
  </Teleport>
</template>
