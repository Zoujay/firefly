<script setup lang="ts">
// 运行情况的四个数字（#ovx-kpis）：流水线、今日执行、成功率、制品库 / 制品；每次刷新时按读到的数据重新整理（见 part.ts）。
// 制品库服务没有响应时最后一张显示“—”
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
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
          <ApiTag m="GET" path="/api/pipelines" note="读出全部流水线，按触发来源计数" />
        </div>
        <div class="kpi-value">{{ k.pipelines }}<small>条</small></div>
        <div class="kpi-foot">制品库 {{ k.artifactOrigin }} · GitHub {{ k.githubOrigin }} · 旧版 {{ k.volcanoOrigin }}</div>
      </div>
      <div class="card kpi">
        <div class="kpi-label">
          <Icon name="history" />
          <span>今日执行</span>
          <ApiTag m="GET" path="/pipeline-builds/stats" note="今天（UTC+8）触发的执行，按现在的状态计数" />
        </div>
        <div class="kpi-value">{{ k.today }}<small>次</small></div>
        <div class="kpi-foot">运行中 {{ k.todayRunning }} · 失败 {{ k.todayFailed }}</div>
      </div>
      <div class="card kpi">
        <div class="kpi-label">
          <Icon name="check" />
          <span>成功率</span>
          <ApiTag m="GET" path="/pipeline-builds/stats" note="近 7 天已经结束的执行：成功 / (成功 + 失败)" />
        </div>
        <div class="kpi-value">{{ k.rate }}<small class="pct">%</small></div>
        <div class="kpi-foot">近 {{ k.span }} 天已结束的 {{ k.finished }} 次执行</div>
      </div>
      <div class="card kpi">
        <div class="kpi-label">
          <Icon name="box" />
          <span>制品库 / 制品</span>
          <ApiTag m="GET" path="…/artifacts?size=100" :svc="9998" note="逐个库读第一页：total 是制品数，今天的上传在第一页里数" />
        </div>
        <div class="kpi-value">{{ k.repos }}<small>个库</small>{{ k.artifacts }}<small>个制品</small></div>
        <div class="kpi-foot">{{ k.artFoot }}</div>
      </div>
    </template>
  </div>
</template>
