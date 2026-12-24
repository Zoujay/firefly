<script setup lang="ts">
// 底部的确认栏（静态页的 barHtml）：将以什么触发、会部署到几台实例、目标机器上的部署锁；没选制品或正在触发时按钮禁用。
// v 是页面重画时算好的值（选中、翻页、点确认、触发失败时才换），轮询读到了新的部署锁，这里的提示也不跟着变
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import type { BarView } from './view'

defineProps<{ v: BarView }>()
const emit = defineEmits<{ go: [] }>()
</script>

<template>
  <div class="tgx-bar" id="tgx-bar" role="region" aria-label="确认触发">
    <div class="tgx-bar-m">
      <div class="tgx-bar-t">
        <template v-if="v.title === 'input'">将手动触发 <b class="unit">{{ v.name }}</b>，不带 triggerInput</template>
        <template v-else-if="v.title === 'chosen'">将以 <b class="mono unit">{{ v.artifact }}</b> 触发 <b class="unit">{{ v.name }}</b></template>
        <template v-else>还没选制品。选好之后，将以它触发 <b class="unit">{{ v.name }}</b></template>
      </div>
      <div class="tgx-bar-s">
        <template v-if="v.busy">正在创建执行…</template>
        <template v-else-if="!v.ok">先在上面选一个制品，才能确认触发</template>
        <template v-else>{{ (v.deploys ? `会部署到 ${v.deploys} 台实例。` : '') + '新执行先保存为“等待”，再经 Outbox 和 Kafka 异步开始运行' }}<template v-if="v.lock"><br><span class="warn-t">#{{ v.lock.id }} 还在 <span class="unit">{{ v.lock.instanceId }}</span> 上部署 <span class="unit">{{ v.lock.appName }}</span>，这次的 <span class="unit">{{ v.lock.job }}</span> 会以 <span class="unit">VOLCANO_DEPLOY_LOCKED</span> 失败</span></template></template>
      </div>
      <ApiTag m="POST" path="/manual_trigger/pipeline" />
    </div>
    <button type="button" class="btn primary" data-act="tgx-go" :disabled="!v.ok || v.busy" @click="emit('go')">
      <template v-if="v.busy"><span class="spin"></span>正在触发…</template>
      <template v-else><Icon name="play" />确认触发</template>
    </button>
  </div>
</template>
