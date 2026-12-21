<script setup lang="ts">
// SNAPSHOT 在触发之后被重新上传的说明（静态页的 snapshotNoteHtml）：失败时这段说明并进失败说明里，其他状态单独显示
import { computed } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import { fmtDay, fmtSize } from '../../lib/format'
import { buildLive } from '../../mock/derived'
import type { ArtifactSnapshot, Build, Pipeline } from '../../mock/types'
import type { DriftInfo } from './drift'

const props = defineProps<{ b: Build; p: Pipeline; a: ArtifactSnapshot; cur: DriftInfo }>()
const live = computed(() => buildLive(props.b))
</script>

<template>
  <div class="callout warn">
    <Icon name="alert" />
    <div style="min-width:0;flex:1">
      <div class="co-t">选中的 SNAPSHOT 在触发之后被重新上传了 <ApiTag m="GET" path="…/artifacts/{artifactName}" :svc="9998" note="和 deployments 里的 artifact 对比 sha256 与大小" /></div>
      <div class="co-d">
        <template v-if="b.status === 'FAILURE' || live">执行在触发时冻结了 <span class="nobr">{{ a.artifactName }}</span> 当时的大小和 SHA-256。之后同名 SNAPSHOT 被覆盖，制品库里现在是另一份内容。{{ b.status === 'FAILURE' ? '再重试这次执行，部署会以 ' : '还没开始的部署任务会以 ' }}<code>ARTIFACT_OVERWRITTEN</code> 失败，命令不会发到实例上。要部署现在的内容，请重新触发。</template>
        <template v-else>执行在触发时冻结了 <span class="nobr">{{ a.artifactName }}</span> 当时的大小和 SHA-256。之后同名 SNAPSHOT 被覆盖，制品库里现在是另一份内容。这次执行部署的是冻结时的旧内容，制品库里的新内容还没有部署过。要部署现在的内容，请重新触发。</template>
      </div>
      <div class="snx-cmp">
        <div><b>这次执行冻结的</b><span class="num">{{ fmtSize(a.sizeBytes) }}</span> · <span class="mono">{{ a.sha256.slice(0, 12) }}…</span><span class="t2"> · {{ fmtDay(b.createdAt) }} 触发</span></div>
        <div><b>制品库里现在的</b><span class="num">{{ fmtSize(cur.sizeBytes) }}</span> · <span class="mono">{{ cur.sha256.slice(0, 12) }}…</span><span class="t2"> · {{ fmtDay(cur.uploadedAt) }} 上传</span></div>
      </div>
      <div class="co-a">
        <a
          class="btn sm"
          :href="`#/pipelines/trigger?pipeline=${p.id}&artifact=${encodeURIComponent(a.artifactName)}`"
        ><Icon name="play" />重新触发</a>
        <a
          v-if="cur.repoSeq != null"
          class="btn sm ghost"
          :href="`#/repositories/${cur.repoSeq}/artifacts/${encodeURIComponent(a.artifactName)}`"
        >查看现在的内容</a>
      </div>
    </div>
  </div>
</template>
