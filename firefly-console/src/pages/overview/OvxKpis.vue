<script setup lang="ts">
// 运行情况的四个数字（#ovx-kpis）：流水线、今日执行、成功率、制品库 / 制品；随模拟执行更新（见 part.ts）
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import NoApiTag from '../../components/NoApiTag.vue'
import { ovxKpis } from './ovx'
import { useOvxPart } from './part'

const { cur: k, sig } = useOvxPart(ovxKpis)
</script>

<template>
  <div class="kpis" id="ovx-kpis">
    <template v-for="s in [sig]" :key="s">
      <div class="card kpi">
        <div class="kpi-label">
          <Icon name="pipeline" />
          <span>流水线</span>
          <NoApiTag tip="没有流水线列表接口，无法统计数量" />
        </div>
        <div class="kpi-value">{{ k.pipelines }}<small>条</small></div>
        <div class="kpi-foot">制品库 {{ k.artifactOrigin }} · GitHub {{ k.githubOrigin }} · 旧版 {{ k.volcanoOrigin }}</div>
      </div>
      <div class="card kpi">
        <div class="kpi-label">
          <Icon name="history" />
          <span>今日执行</span>
          <NoApiTag tip="没有执行列表，执行也没有时间字段" />
        </div>
        <div class="kpi-value">{{ k.today }}<small>次</small></div>
        <div class="kpi-foot">运行中 {{ k.todayRunning }} · 失败 {{ k.todayFailed }}</div>
      </div>
      <div class="card kpi">
        <div class="kpi-label">
          <Icon name="check" />
          <span>成功率</span>
          <NoApiTag tip="没有执行列表，无法统计成功率" />
        </div>
        <div class="kpi-value">{{ k.rate }}<small class="pct">%</small></div>
        <div class="kpi-foot">近 {{ k.span }} 天已结束的 {{ k.finished }} 次执行</div>
      </div>
      <div class="card kpi">
        <div class="kpi-label">
          <Icon name="box" />
          <span>制品库 / 制品</span>
          <ApiTag m="GET" path="…/artifacts?size=1" :svc="9998" note="逐个库读 total" />
        </div>
        <div class="kpi-value">{{ k.repos }}<small>个库</small>{{ k.artifacts }}<small>个制品</small></div>
        <div class="kpi-foot">今天上传了 {{ k.uploadsToday }} 个</div>
      </div>
    </template>
  </div>
</template>
