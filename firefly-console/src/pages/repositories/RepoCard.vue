<script setup lang="ts">
// 制品库列表里的一张卡片（静态页 pageRepos 里的 card(r)）：名字、描述、bucket、制品数、在用的流水线、创建时间和操作按钮。
// 制品数 n、最近上传的制品 last 和引用它的流水线 pipes 由列表页在重画时算好传进来（pipes 为 null：流水线服务没有响应）；
// “不能删除”“删除”两个按钮只把库的 id 交给列表页处理（静态页里是列表根元素上的 [data-why]、[data-del] 点击监听）
import type { Artifact, Repo } from '../../api/artifact'
import type { ArtifactPipelineSummary } from '../../api/pipeline'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import TypeBadge from '../../components/TypeBadge.vue'
import { fmtDay, fmtTime } from '../../lib/format'

defineProps<{ r: Repo; n: number; last?: Artifact; pipes: readonly ArtifactPipelineSummary[] | null }>()
const emit = defineEmits<{ why: [id: string]; del: [id: string] }>()
</script>

<template>
  <div class="card repo-card" :data-kbd-row="'repo-' + r.id">
    <div class="rc-top">
      <span class="rc-ico">
        <Icon name="repo" />
      </span>
      <div style="min-width:0;flex:1">
        <a class="rc-name" :href="`#/repositories/${r.id}`" data-kbd-open>{{ r.name }}</a>
        <div class="rc-desc">
          <template v-if="r.description">{{ r.description }}</template>
          <span v-else class="dim">没有描述</span>
        </div>
      </div>
      <TypeBadge :t="r.type" />
    </div>
    <dl class="rc-meta">
      <div>
        <dt>Bucket</dt>
        <dd class="mono">{{ r.bucket }}</dd>
      </div>
      <div>
        <dt>制品 <ApiTag m="GET" path="…/artifacts?size=1" :svc="9998" note="读 total" /></dt>
        <dd>
          <template v-if="last">{{ n }} 个 · 最近上传 {{ fmtDay(last.uploadedAt) }}</template>
          <span v-else class="dim">还没有制品</span>
        </dd>
      </div>
      <div>
        <dt>流水线 <ApiTag m="GET" path="/api/pipelines" note="制品库来源、originInfo.repositoryId 是这个库的流水线" /></dt>
        <dd>
          <span v-if="!pipes" class="dim">流水线服务没有响应</span>
          <template v-else-if="pipes.length">
            <template v-for="(p, i) in pipes" :key="p.id">
              <span v-if="i" class="dim">、</span>
              <a class="mono nobr" :href="`#/builds?pipeline=${p.id}`">{{ p.name }}</a>
            </template>
          </template>
          <span v-else class="dim">还没有流水线使用</span>
        </dd>
      </div>
      <div>
        <dt>创建于</dt>
        <dd>{{ fmtTime(r.createdAt) }}</dd>
      </div>
    </dl>
    <div class="rc-acts">
      <a class="btn sm" :href="`#/repositories/${r.id}`">查看制品</a>
      <a class="btn sm ghost" :href="`#/upload?repository=${r.id}`"><Icon name="upload" />上传</a>
      <span class="spacer"></span>
      <ApiTag m="DELETE" path="/api/artifacts/repositories/{id}" :svc="9998" note="成功返回 204" />
      <span class="api-tag rx-part" title="有制品时返回 409 ARTIFACT_REPOSITORY_NOT_EMPTY">部分支持（只能删除空库）</span>
      <button
        v-if="n"
        type="button"
        class="btn sm ghost"
        :data-why="r.id"
        :title="`库里有 ${n} 个制品，不能删除`"
        @click="emit('why', r.id)"
      ><Icon name="lock" />不能删除</button>
      <button v-else type="button" class="btn sm ghost danger" :data-del="r.id" @click="emit('del', r.id)"><Icon name="trash" />删除</button>
    </div>
  </div>
</template>
