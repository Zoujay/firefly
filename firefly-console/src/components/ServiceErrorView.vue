<script setup lang="ts">
// “暂时读不到数据”：页面主要的数据源出错了（不是“没有这个东西”的 404，那是 NotFoundView）。页面在首屏读取失败时渲染它，
// 代替自己的内容：结构和 NotFoundView 一样（.nf），大号数字是 HTTP 状态（没有拿到响应时是“—”），说明是 errorText 的文字。
// 它把顶栏的标题换成“读不到数据”（nav、crumbs 可以改）；“重新加载”整页重新打开。
// 概览自己读不到数据时不显示“回到概览”：它指向正在看的这一页，点了什么也不会发生
import { errorText } from '../api/errors'
import type { ApiError } from '../api/http'
import { usePage, type Crumb } from '../shell/page'

const props = withDefaults(defineProps<{ error: ApiError; nav?: string; crumbs?: readonly Crumb[] }>(), {
  nav: '',
  crumbs: () => [['读不到数据']] as const,
})
usePage(() => ({ title: '读不到数据', nav: props.nav, crumbs: props.crumbs }))
const reload = (): void => location.reload()
</script>

<template>
  <div class="nf">
    <div class="nf-code">{{ error.status || '—' }}</div>
    <h1 class="ph-title" style="justify-content:center;margin-top:16px">暂时读不到数据</h1>
    <p class="ph-lede" style="margin:12px auto 0">{{ errorText(error) }}服务恢复后点“重新加载”。</p>
    <div class="row" style="justify-content:center;margin-top:26px">
      <button type="button" class="btn primary" @click="reload">重新加载</button>
      <a v-if="nav !== 'overview'" class="btn" href="#/">回到概览</a>
    </div>
    <p class="help" style="margin-top:22px">按 <kbd class="kx-key">?</kbd> 查看全部快捷键。</p>
  </div>
</template>
