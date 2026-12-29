<script setup lang="ts">
// 建议的下一步（#ovx-next-box，静态页的 ovxNextHtml）：从读到的执行和制品里整理，最多四条；一条都没有时显示“现在没有需要处理的事”
// （后半句按页面知道多少来说，见 ovx.ts 的 ovxNext）。
// 每次刷新时重新整理（见 part.ts）：执行失败、重试、跑完时卡片会增减和挪位置，焦点按位置放回（见 keepFocus.ts）
import { ref } from 'vue'
import Icon from '../../components/Icon.vue'
import { fmtDur } from '../../lib/format'
import { requestRetry } from '../../services/retry'
import { useKeepFocus } from './keepFocus'
import OvxSince from './OvxSince.vue'
import { ovxNext } from './ovx'
import { useOvxPart } from './part'

const box = ref<HTMLElement | null>(null)
useKeepFocus(box)
const { cur, sig } = useOvxPart(ovxNext)
</script>

<template>
  <div ref="box" id="ovx-next-box">
    <template v-for="s in [sig]" :key="s">
      <div v-if="!cur.list.length" class="card ovx-quiet">
        <Icon name="check" />
        <span>{{ cur.quiet }}</span>
      </div>
      <div v-else class="ovx-next">
        <div v-for="n in cur.list" :key="n.vkey" class="card ovx-card" :data-kbd-row="'next-' + n.key">
          <span :class="'ovx-tag ' + n.tone"><Icon :name="n.icon" />{{ n.tag }}</span>
          <div class="ovx-card-t">
            <template v-if="n.kind === 'fail' || n.kind === 'run'">{{ n.name }} <span class="id">#{{ n.id }}</span> {{ n.after }}</template>
            <template v-else>{{ n.title }}</template>
          </div>
          <p class="ovx-card-d">
            <template v-if="n.kind === 'fail'"><code v-if="n.code">{{ n.code }}</code>{{ n.text }}</template>
            <template v-else-if="n.kind === 'run'">
              <template v-if="n.what.k === 'pending'">已经保存，正在等 Kafka 把它变成运行中，已经过了 <OvxSince :since="n.since" />。{{ n.tail }}</template>
              <template v-else-if="n.what.k === 'over'">任务 <code>{{ n.what.job }}</code> 在实例 <code>{{ n.what.inst }}</code> 上已经超过 {{ fmtDur(n.what.timeout) }}的超时，还没有结论，服务端会记成超时或结果未知，已经过了 <OvxSince :since="n.since" />。{{ n.tail }}</template>
              <template v-else-if="n.what.k === 'deploy'">任务 <code>{{ n.what.job }}</code> 正在把 <code>{{ n.what.art }}</code> 部署到实例 <code>{{ n.what.inst }}</code>，已经过了 <OvxSince :since="n.since" />。{{ n.tail }}</template>
              <template v-else-if="n.what.k === 'job'">正在执行 <code>{{ n.what.job }}</code>，已经过了 <OvxSince :since="n.since" />。{{ n.tail }}</template>
              <template v-else>正在运行，已经过了 <OvxSince :since="n.since" />。{{ n.tail }}</template>
            </template>
            <template v-else-if="n.kind === 'fresh'"><code>{{ n.art }}</code>{{ n.text }}</template>
            <template v-else-if="n.kind === 'back'">#{{ n.lastId }} 部署 <code>{{ n.lastArt }}</code> 失败了。上一次成功的是 #{{ n.goodId }} 部署的 <code>{{ n.goodArt }}</code>，它还在可选范围内；新版本一时修不好的话，可以先用它触发一次。</template>
            <template v-else>{{ n.text }}</template>
          </p>
          <div class="ovx-card-a">
            <template v-if="n.kind === 'fail'">
              <a class="btn sm" :href="`#/builds/${n.id}`" data-kbd-open><Icon name="terminal" />查看输出</a>
              <button
                type="button"
                class="btn sm primary"
                data-act="retry"
                :data-id="n.id"
                data-kbd="retry"
                @click="requestRetry(n.id)"
              ><Icon name="retry" />重试</button>
            </template>
            <a v-else-if="n.kind === 'run'" class="btn sm" :href="`#/builds/${n.id}`" data-kbd-open><Icon name="eye" />查看进度</a>
            <a v-else-if="n.kind === 'fresh'" class="btn sm" :href="n.href" data-kbd-open><Icon name="play" />用它触发 {{ n.pname }}</a>
            <a v-else-if="n.kind === 'back'" class="btn sm" :href="n.href" data-kbd-open><Icon name="play" />用它触发</a>
            <template v-else-if="n.kind === 'empty'">
              <a class="btn sm" :href="`#/upload?repository=${n.repoId}`" data-kbd-open><Icon name="upload" />上传第一个制品</a>
              <a class="btn sm ghost" :href="`#/pipelines/new?repository=${n.repoId}`">用它新建流水线</a>
            </template>
            <a v-else class="btn sm" :href="`#/pipelines/new?repository=${n.repoId}`" data-kbd-open><Icon name="plus" />用它新建流水线</a>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>
