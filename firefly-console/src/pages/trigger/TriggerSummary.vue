<script setup lang="ts">
// “触发源”卡片下面的摘要（静态页的 summary()）：目标机器上还没结束的部署（部署锁）、编号、最近一次执行、阶段、部署到哪些实例。
// 内容在创建时按当时的数据算好、之后不再变；要刷新时由 TriggerLive 换一个 key 重新创建（静态页的 sum.innerHTML = summary()）
import CopyLine from '../../components/CopyLine.vue'
import Icon from '../../components/Icon.vue'
import NoApiTag from '../../components/NoApiTag.vue'
import StChip from '../../components/StChip.vue'
import { fmtDay, shortSha } from '../../lib/format'
import { deployJobsOf, latestBuildOf } from '../../mock/derived'
import type { Pipeline } from '../../mock/types'
import StageFlow from './StageFlow.vue'
import { locksOf } from './state'

const props = defineProps<{ p: Pipeline }>()
const p = props.p
const last = latestBuildOf(p)
const lb = last ? { id: last.id, status: last.status, day: fmtDay(last.createdAt) } : null
const deploys = deployJobsOf(p).map((j) => j.pluginRaw.instanceId)
const locks = locksOf(p).map(({ j, h }) => ({ bid: h.b.id, jobName: h.r.jobName, phase: h.r.phase, instanceId: j.pluginRaw.instanceId, appName: j.pluginRaw.appName, name: j.name }))
</script>

<template>
  <div v-if="locks.length" class="callout warn" style="margin-top:12px">
    <Icon name="lock" />
    <div style="min-width:0">
      <div class="co-t">目标机器上还有部署没结束</div>
      <div class="co-d"><template v-for="(l, i) in locks" :key="'h' + i"><a class="mono" :href="`#/builds/${l.bid}`">#{{ l.bid }}</a> 的 <code class="idn" :title="l.jobName">{{ l.jobName }}</code> 还在 <code>{{ l.instanceId }}</code> 上部署 <code>{{ l.appName }}</code>{{ `（${l.phase}）${i < locks.length - 1 ? '；' : '。同一台机器上同一个应用同时只能有一次部署：现在触发，'}` }}</template><template v-for="(l, i) in locks" :key="'j' + i"><code class="idn" :title="l.name">{{ l.name }}</code>{{ i < locks.length - 1 ? '、' : ' 会以 ' }}</template><code>VOLCANO_DEPLOY_LOCKED</code>（退出码 201）失败，机器上什么都不会改。等那次部署结束后再触发。</div>
    </div>
  </div>
  <div class="tp-sum">
    <div class="tp-kv">
      <span class="k">编号</span>
      <span class="v"><span class="id">#{{ p.id }}</span> <span class="t2">·</span> <CopyLine :text="p.uuid" :shown="shortSha(p.uuid)" cls="id" /></span>
    </div>
    <div class="tp-kv">
      <span class="k">最近一次</span>
      <span class="v"><template v-if="lb"><StChip :s="lb.status" /> <a class="id" :href="`#/builds/${lb.id}`">#{{ lb.id }}</a> <span class="t2">{{ lb.day }}</span></template><span v-else class="t2">还没有执行过</span> <NoApiTag tip="没有按流水线列出执行的接口，执行也没有时间字段：最近一次是控制台自己记下的" /></span>
    </div>
    <div class="tp-kv">
      <span class="k">阶段</span>
      <span class="v">
        <StageFlow :p="p" />
      </span>
    </div>
    <div v-if="deploys.length" class="tp-kv">
      <span class="k">部署到</span>
      <span class="v">
        <template v-for="(d, i) in deploys" :key="i">
          <span v-if="i" class="t2">、</span>
          <span class="mono">{{ d }}</span>
        </template>
      </span>
    </div>
  </div>
</template>
