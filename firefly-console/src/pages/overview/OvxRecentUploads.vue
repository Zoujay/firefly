<script setup lang="ts">
// 最近上传（#ovx-ra）：每个库第一页的制品放在一起，按上传时间取最新的六个；“几分钟前”在每次刷新时按当时的时间重新算（见 part.ts）。
// 还没有任何制品时说明还没有上传过；制品库服务没有响应时说明读不到
import { ref } from 'vue'
import Icon from '../../components/Icon.vue'
import SnapBadge from '../../components/SnapBadge.vue'
import { byUploadedDesc } from '../../lib/builds'
import { fmtSize, rel } from '../../lib/format'
import { OVD } from './data'
import { useKeepFocus } from './keepFocus'
import { useOvxPart } from './part'

const box = ref<HTMLElement | null>(null)
useKeepFocus(box)
interface Row { repoId: string; name: string; snapshot: boolean; repoName: string; size: string; when: string }
const { cur, sig } = useOvxPart((): { down: boolean; rows: Row[] } => {
  const art = OVD.art
  if (!art) return { down: true, rows: [] }
  const all = art.repos.flatMap((r) => r.items.map((a) => ({ a, repoId: r.repo.id, repoName: r.repo.name })))
  all.sort((x, y) => byUploadedDesc(x.a, y.a))
  return {
    down: false,
    rows: all.slice(0, 6).map(({ a, repoId, repoName }) => ({ repoId, name: a.artifactName, snapshot: a.snapshot, repoName, size: fmtSize(a.sizeBytes), when: rel(a.uploadedAt) })),
  }
})
</script>

<template>
  <div ref="box" class="list" id="ovx-ra">
    <template v-for="s in [sig]" :key="s">
      <p v-if="cur.down" class="help" style="margin:0;padding:14px 16px">制品库服务没有响应。</p>
      <p v-else-if="!cur.rows.length" class="help" style="margin:0;padding:14px 16px">还没有上传过制品。</p>
      <a
        v-for="a in cur.rows"
        :key="a.repoId + '/' + a.name"
        class="li ov-row2"
        :href="`#/repositories/${a.repoId}/artifacts/${encodeURIComponent(a.name)}`"
        :data-kbd-row="`ova-${a.repoId}-${a.name}`"
      >
        <span class="f-ico">
          <Icon name="file" />
        </span>
        <div style="min-width:0">
          <div class="li-title">
            <span class="ell mono-name" :title="a.name">{{ a.name }}</span>
            <SnapBadge :a="a" />
          </div>
          <div class="li-line">{{ a.repoName }} · {{ a.size }}</div>
        </div>
        <span class="ov-time">{{ a.when }}</span>
      </a>
    </template>
  </div>
</template>
