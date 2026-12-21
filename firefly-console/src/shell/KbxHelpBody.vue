<script setup lang="ts">
// 键盘快捷键说明（静态页 kbxHelp 的正文）：按 ? 或顶栏最右边的键盘按钮打开
import { KBX_GO } from './kbx'

const groups: Array<[string, Array<[string, string]>]> = [
  ['跳转：先按 g，再在 1.5 秒内按第二个键', Object.entries(KBX_GO).map(([k, v]): [string, string] => [`g ${k}`, v[1]])],
  ['列表和执行', [['j', '选中下一行'], ['k', '选中上一行'], ['Enter', '打开选中的行'], ['空格', '执行记录：打开或收起选中那次执行的摘要'], ['r', '重试失败的执行：执行记录里是选中的那一次，其他页面是页面上那一次（都会先确认）']]],
  ['通用', [['?', '显示这份快捷键说明'], ['Shift D', '切换浅色 / 深色'], ['Shift A', '打开或关闭接口标注'], ['Esc', '关闭对话框、菜单、抽屉或执行摘要，取消选中的行']]],
  ['导航树', [['↑ ↓', '在入口之间移动'], ['← →', '收起或展开分组'], ['Home End', '跳到第一个或最后一个入口']]],
]
</script>

<template>
  <p class="kx-note">在输入框、文本框和下拉框里打字时，这些快捷键都不生效；对话框打开时只有 Esc 有效。</p>
  <div class="kx-help">
    <section v-for="[t, rows] in groups" :key="t">
      <h3>{{ t }}</h3>
      <dl>
        <template v-for="[k, d] in rows" :key="k">
          <dt>
            <template v-for="(x, i) in k.split(' ')" :key="i">
              <span v-if="i" class="kx-then"></span>
              <kbd class="kx-key">{{ x }}</kbd>
            </template>
          </dt>
          <dd>{{ d }}</dd>
        </template>
      </dl>
    </section>
  </div>
</template>
