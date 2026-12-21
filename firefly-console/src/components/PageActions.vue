<script setup lang="ts">
// 页面的顶栏按钮：<PageActions><a class="btn primary" href="…">…</a></PageActions>。写在页面模板里，内容显示在顶栏的 #top-actions 里，
// 和面包屑一起在导航的那一刻出现（骨架阶段也在）。插槽里可以用页面自己的响应式数据和事件处理函数
import { onBeforeUnmount, useSlots } from 'vue'
import { registerPageActions } from '../shell/page'

const slots = useSlots()
onBeforeUnmount(registerPageActions(() => (slots.default ? slots.default() : [])))
</script>

<template>

</template>
