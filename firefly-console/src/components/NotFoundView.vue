<script setup lang="ts">
// “找不到页面”（静态页的 pageNotFound(path, msg, { back, nav, crumbs })）。页面在编号对不上时渲染它，代替自己的内容：
// 它会把顶栏的标题和面包屑换成“找不到页面”（nav、crumbs 可以改），第二个按钮默认是“看看执行记录”，back 可以换成回到上一级。
// 默认插槽是说明文字（静态页的 msg），不给时显示“没有找到 #path 对应的页面……”
import { usePage, type Crumb } from '../shell/page'

const props = withDefaults(defineProps<{ path?: string; back?: readonly [string, string]; nav?: string; crumbs?: readonly Crumb[] }>(), {
  path: '',
  back: () => ['看看执行记录', '#/builds'] as const,
  nav: '',
  crumbs: () => [['找不到页面']] as const,
})
usePage(() => ({ title: '找不到页面', nav: props.nav, crumbs: props.crumbs }))
</script>

<template>
  <div class="nf">
    <div class="nf-code">404</div>
    <h1 class="ph-title" style="justify-content:center;margin-top:16px">这里什么也没有</h1>
    <p class="ph-lede" style="margin:12px auto 0">
      <slot>没有找到 <span class="mono">#{{ path }}</span> 对应的页面。可能是链接写错了，也可能它已经不在了。</slot>
    </p>
    <div class="row" style="justify-content:center;margin-top:26px">
      <a class="btn primary" href="#/">回到概览</a>
      <a class="btn" :href="back[1]">{{ back[0] }}</a>
    </div>
    <p class="help" style="margin-top:22px">按 <kbd class="kx-key">?</kbd> 查看全部快捷键。</p>
  </div>
</template>
