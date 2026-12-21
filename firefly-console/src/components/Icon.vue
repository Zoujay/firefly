<script setup lang="ts">
// 图标：渲染出来的 SVG 和静态页 ic(name) 拼出来的一样（静态页的 class 是 "i "，末尾多一个空格，看不出区别）
import { ICONS, type IconName } from '../lib/icons'

defineProps<{ name: IconName }>()
</script>

<template>
  <svg
    class="i"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.7"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
    v-html="ICONS[name] || ''"
  ></svg>
</template>
