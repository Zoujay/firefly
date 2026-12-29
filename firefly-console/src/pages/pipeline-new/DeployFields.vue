<script setup lang="ts">
// VOLCANO_DEPLOY 任务的配置（静态页的 deployFields）：实例、应用名、部署脚本（下面是可以插入的环境变量）、运行用户和超时。
// j 是检查器创建时选中的那个任务：输入框的值、部署脚本（和静态页一样写在标签里面）都只在创建时写进去，并且和静态页一样
// 经过 HTML 解析（见 html.ts）。
// 应用名下面的目录也一样：静态页输入时想原地更新它，但选择器用的是整个字段路径（j.….appName），和 data-app-dir 的值
// （j.…）对不上，所以实际上只在整块重画时才变，这里照样只在创建时取一次（应用名还没填时写一个占位）
import NoApiTag from '../../components/NoApiTag.vue'
import CountSpan from './CountSpan.vue'
import { usePnx } from './ctx'
import { htmlText, htmlTextarea, vInitAttr } from './html'
import { ENV_VARS, type PnxJob } from './pnx'

// describedby：实例 ID 和应用名输入框额外关联的说明（检查器里并行部署冲突的提示），没有时不写 aria-describedby
const props = defineProps<{ k: string; id: string; j: PnxJob; describedby?: string }>()
const { errOf, inv } = usePnx()
const script = htmlTextarea(props.j.deploy.deployScript)
const appDir = htmlText(`/opt/firefly/${props.j.deploy.appName || '<appName>'}`)
</script>

<template>
  <div class="grid2">
    <div class="field">
      <label class="lbl" :for="`${id}-inst`">实例 ID <code>instanceId</code><NoApiTag tip="没有列出 ECS 实例的接口，只能手动填写" label="需手动填写" /></label>
      <input
        class="inp mono"
        :id="`${id}-inst`"
        :data-f="`${k}.instanceId`"
        v-init-attr:value="j.deploy.instanceId"
        placeholder="i-yc8m3k2q7w1z5x9v4b6n"
        autocomplete="off"
        spellcheck="false"
        :aria-invalid="inv(`${k}.instanceId`)"
        :aria-describedby="describedby"
      >
      <div class="field-foot">
        <span class="err" :data-err="`${k}.instanceId`">{{ errOf(`${k}.instanceId`) }}</span>
      </div>
      <p class="help">cn-beijing 里运行 Linux、云助手在线的实例。</p>
    </div>
    <div class="field">
      <label class="lbl" :for="`${id}-app`">应用名 <code>appName</code></label>
      <input
        class="inp mono"
        :id="`${id}-app`"
        :data-f="`${k}.appName`"
        v-init-attr:value="j.deploy.appName"
        placeholder="order-service"
        autocomplete="off"
        spellcheck="false"
        :aria-invalid="inv(`${k}.appName`)"
        :aria-describedby="describedby"
      >
      <div class="field-foot">
        <span class="err" :data-err="`${k}.appName`">{{ errOf(`${k}.appName`) }}</span>
      </div>
      <p class="help">放在 <code :data-app-dir="k">{{ appDir }}</code>，保留最近 5 个发布。</p>
    </div>
  </div>
  <div class="field">
    <label class="lbl" :for="`${id}-script`">部署脚本 <code>deployScript</code></label>
    <textarea
      class="ta code-ta"
      :id="`${id}-script`"
      :data-f="`${k}.deployScript`"
      rows="7"
      spellcheck="false"
      placeholder="set -euo pipefail"
      :aria-invalid="inv(`${k}.deployScript`)"
    >{{ script }}</textarea>
    <div class="field-foot">
      <span class="err" :data-err="`${k}.deployScript`">{{ errOf(`${k}.deployScript`) }}</span>
      <CountSpan :k="`${k}.deployScript`" />
    </div>
    <div class="env-chips">
      <button
        v-for="v in ENV_VARS"
        :key="v"
        type="button"
        class="env-chip"
        :data-insert="`$${v}`"
        :data-target="`${id}-script`"
        title="插入到光标处"
      >{{ '$' + v }}</button>
    </div>
    <p class="help">以 runAs 用户在 /bin/bash 下执行，工作目录是新的发布目录。退出码 0 表示成功，200–210 是保留值；失败时 current 会切回上一个版本。脚本要能重复执行，而且以明文保存，别写入密钥。</p>
  </div>
  <div class="grid2">
    <div class="field">
      <label class="lbl" :for="`${id}-runas`">运行用户 <code>runAs</code><span class="opt">默认 root</span></label>
      <input
        class="inp mono"
        :id="`${id}-runas`"
        :data-f="`${k}.runAs`"
        v-init-attr:value="j.deploy.runAs"
        placeholder="root"
        autocomplete="off"
        spellcheck="false"
        :aria-invalid="inv(`${k}.runAs`)"
      >
      <div class="field-foot">
        <span class="err" :data-err="`${k}.runAs`">{{ errOf(`${k}.runAs`) }}</span>
      </div>
    </div>
    <div class="field">
      <label class="lbl" :for="`${id}-to`">超时 <code>timeoutSeconds</code><span class="opt">默认 300</span></label>
      <span class="inp-wrap">
        <input
          class="inp mono"
          :id="`${id}-to`"
          :data-f="`${k}.timeoutSeconds`"
          v-init-attr:value="j.deploy.timeoutSeconds"
          inputmode="numeric"
          placeholder="300"
          autocomplete="off"
          :aria-invalid="inv(`${k}.timeoutSeconds`)"
        >
        <span class="inp-suffix">秒</span>
      </span>
      <div class="field-foot">
        <span class="err" :data-err="`${k}.timeoutSeconds`">{{ errOf(`${k}.timeoutSeconds`) }}</span>
      </div>
      <p class="help">30–480 秒，包含下载、解包和脚本。</p>
    </div>
  </div>
</template>
