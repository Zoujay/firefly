<script setup lang="ts">
// 最近上传（#ovx-ra）：所有库的制品放在一起，按上传时间取最新的六个；“几分钟前”在每次刷新时按当时的时间重新算（见 part.ts）
import { ref } from 'vue'
import Icon from '../../components/Icon.vue'
import SnapBadge from '../../components/SnapBadge.vue'
import { fmtSize, rel } from '../../lib/format'
import { allArtifacts } from '../../mock/derived'
import { useKeepFocus } from './keepFocus'
import { useOvxPart } from './part'

const box = ref<HTMLElement | null>(null)
useKeepFocus(box)
const { cur: rows, sig } = useOvxPart(() => allArtifacts().slice(0, 6).map((a) => ({
  seq: a.repo.seq, name: a.artifactName, snapshot: a.snapshot, repoName: a.repo.name, size: fmtSize(a.sizeBytes), when: rel(a.uploadedAt),
})))
</script>

<template>
  <div ref="box" class="list" id="ovx-ra">
    <template v-for="s in [sig]" :key="s">
      <a
        v-for="a in rows"
        :key="a.seq + '/' + a.name"
        class="li ov-row2"
        :href="`#/repositories/${a.seq}/artifacts/${encodeURIComponent(a.name)}`"
        :data-kbd-row="`ova-${a.seq}-${a.name}`"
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
