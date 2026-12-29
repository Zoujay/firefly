<script setup lang="ts">
// 侧边栏（aside#sidebar）：标志、“新建”菜单、导航树，底部是两个服务的状态、时区说明、主题按钮和接口标注开关
import { SERVICE_STATE, type ServiceState } from '../api/http'
import FireflyLogo from '../components/FireflyLogo.vue'
import Icon from '../components/Icon.vue'
import type { IconName } from '../lib/icons'
import { toast } from '../services/toast'
import ShellTree from './ShellTree.vue'
import { setApi, setMenu, ui } from './ui'

const menu: Array<[string, IconName, string, string]> = [
  ['#/pipelines/new', 'pipeline', '新建流水线', '编排阶段、任务链和任务'],
  ['#/repositories/new', 'repo', '新建制品库', '在 TOS bucket 里建一个目录'],
  ['#/upload', 'upload', '上传制品', 'jar、war、二进制或压缩包'],
]
// 焦点离开“新建”按钮和它的菜单（比如按 Tab 到了导航树）时收起菜单，免得菜单盖住刚获得焦点的控件
function onFocusOut(e: FocusEvent) {
  const wrap = e.currentTarget as HTMLElement
  if (ui.menuOpen && !(e.relatedTarget instanceof Node && wrap.contains(e.relatedTarget))) setMenu(false)
}
function onApiChange(e: Event) {
  const on = (e.target as HTMLInputElement).checked
  setApi(on)
  toast(on ? '已打开接口标注：页面上会标出对应的后端接口' : '已关闭接口标注', 'info', 2400)
}
// 服务状态是最近一次请求的结果（见 api/http.ts 的 SERVICE_STATE）：有响应是“正常”（绿点），没有响应是黄点，
// 刚打开、第一次请求还没回来时是灰点
const stateZh = (s: ServiceState): string => (s === 'ok' ? '正常' : s === 'down' ? '没有响应' : '检查中')
const dotClass = (s: ServiceState): string[] => ['dot', s === 'ok' ? 'ok' : s === 'down' ? 'warn' : '']
</script>

<template>
  <aside class="sidebar" id="sidebar" aria-label="侧边栏">
    <div class="side-top">
      <a class="brand" href="#/" aria-label="Firefly 概览">
        <FireflyLogo />
        <span class="brand-name">Firefly</span>
        <span class="brand-tag">控制台</span>
      </a>
      <div class="new-wrap" @focusout="onFocusOut">
        <button
          type="button"
          class="btn btn-new"
          id="new-btn"
          aria-haspopup="menu"
          :aria-expanded="ui.menuOpen"
          aria-controls="new-menu"
        >
          <span class="plus">
            <Icon name="plus" />
          </span>
          <span>新建</span>
          <span class="chev">
            <Icon name="chevD" />
          </span>
        </button>
        <div :class="['menu', { open: ui.menuOpen }]" id="new-menu" role="menu" aria-label="新建">
          <a v-for="[h, i, t, d] in menu" :key="h" class="menu-item" role="menuitem" :href="h">
            <Icon :name="i" />
            <span>{{ t }}<small>{{ d }}</small></span>
          </a>
        </div>
      </div>
    </div>
    <ShellTree />
    <!-- 两个服务排在一行，悬停看服务名、地址和状态；最后是时区说明 -->
    <div class="side-foot" id="side-foot">
      <div class="sf-svc">
        <span>服务</span>
        <span class="svc" :title="`流水线服务 firefly-app · localhost:9999 · ${stateZh(SERVICE_STATE.pipeline)}`"><span :class="dotClass(SERVICE_STATE.pipeline)" aria-hidden="true"></span><span class="sr">流水线服务，{{ stateZh(SERVICE_STATE.pipeline) }}，</span>:9999</span>
        <span class="svc" :title="`制品库服务 firefly-artifact · localhost:9998 · ${stateZh(SERVICE_STATE.artifact)}`"><span :class="dotClass(SERVICE_STATE.artifact)" aria-hidden="true"></span><span class="sr">制品库服务，{{ stateZh(SERVICE_STATE.artifact) }}，</span>:9998</span>
        <span class="sf-sim" title="页面上的时间都按 UTC+8">UTC+8</span>
      </div>
      <div class="side-controls">
        <div class="seg seg-side" role="group" aria-label="主题">
          <button
            type="button"
            data-theme-set="light"
            :aria-pressed="ui.theme === 'light'"
            aria-label="浅色"
            title="浅色（Shift D 切换）"
          >
            <Icon name="sun" />
            <span class="sx-t">浅色</span>
          </button>
          <button
            type="button"
            data-theme-set="dark"
            :aria-pressed="ui.theme === 'dark'"
            aria-label="深色"
            title="深色（Shift D 切换）"
          >
            <Icon name="moon" />
            <span class="sx-t">深色</span>
          </button>
        </div>
        <label class="switch-row" for="api-toggle" title="在页面上标出每个页面和操作对应的后端接口（Shift A 切换）">接口标注<input type="checkbox" class="switch" id="api-toggle" :checked="ui.api" @change="onApiChange"></label>
      </div>
    </div>
  </aside>
</template>
