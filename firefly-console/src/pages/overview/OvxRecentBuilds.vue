<script setup lang="ts">
// 最近执行（#ovx-rb）：编号最大的六次执行；状态随模拟执行更新（见 part.ts）
import { ref } from 'vue'
import StChip from '../../components/StChip.vue'
import TriggerMain from '../../components/TriggerMain.vue'
import { fmtDay } from '../../lib/format'
import { pipelineById, sortedBuilds } from '../../mock/derived'
import type { BuildTriggerInfo } from '../../mock/types'
import { useKeepFocus } from './keepFocus'
import { useOvxPart } from './part'

const box = ref<HTMLElement | null>(null)
useKeepFocus(box)
// 每一行要显示的东西，取成普通数据；b 是给 TriggerMain 用的触发信息的副本（触发方式和制品在执行的一生里都不变，
// 只取这几项：整个执行带着任务和部署记录，每走一步都在变）
const { cur: rows, sig } = useOvxPart(() => sortedBuilds().slice(0, 6).map((x) => {
  const b: BuildTriggerInfo = { pipelineId: x.pipelineId, artifact: x.artifact ? { ...x.artifact } : null, trigger: { ...x.trigger } }
  return { b, id: x.id, status: x.status, name: pipelineById(x.pipelineId)?.name ?? '', when: fmtDay(x.createdAt) }
}))
</script>

<template>
  <div ref="box" class="list" id="ovx-rb">
    <template v-for="s in [sig]" :key="s">
      <a v-for="r in rows" :key="r.id" class="li ov-row" :href="`#/builds/${r.id}`" :data-kbd-row="`ovb-${r.id}`">
        <span>
          <StChip :s="r.status" />
        </span>
        <div style="min-width:0">
          <div class="li-title">
            <span class="ell">{{ r.name }}</span>
            <span class="id">#{{ r.id }}</span>
          </div>
          <div class="li-line">
            <TriggerMain :b="r.b" />
          </div>
        </div>
        <span class="ov-time">{{ r.when }}</span>
      </a>
    </template>
  </div>
</template>
