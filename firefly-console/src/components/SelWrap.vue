<script setup lang="ts">
// 下拉框外面那层：右边画一个向下的箭头（静态页的 selWrap）。用法：<SelWrap><select class="sel">…</select></SelWrap>
import Icon from './Icon.vue'
</script>

<template>
  <span class="sel-wrap">
    <slot />
    <span class="chev">
      <Icon name="chevD" />
    </span>
  </span>
</template>
