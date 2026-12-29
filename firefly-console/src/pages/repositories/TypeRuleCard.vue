<script setup lang="ts">
// “三种类型分别接受什么”里的一张卡片（静态页 pageRepos 里的 typeCards()）：接受的文件、命名例子和在用的制品库；
// 在用的制品库 used 由列表页在重画时算好传进来
import { computed } from 'vue'
import type { Repo, RepoType } from '../../api/artifact'
import Icon from '../../components/Icon.vue'
import NamingExampleIo from '../../components/NamingExampleIo.vue'
import TypeBadge from '../../components/TypeBadge.vue'
import { acceptLine, NAMING_RULES } from '../../lib/naming'

const props = defineProps<{ t: RepoType; used: readonly Repo[] }>()
const R = computed(() => NAMING_RULES[props.t])
</script>

<template>
  <div class="card rx-type">
    <div class="rx-type-h">
      <TypeBadge :t="t" />
      <h3 class="card-title">{{ R.name }}</h3>
    </div>
    <p class="rx-acc">{{ acceptLine(t) }}<small>{{ R.note }}</small></p>
    <ul class="rx-ex" :aria-label="`${t} 的命名例子`">
      <li v-for="([f, v, out, why], i) in R.ok" :key="'ok' + i" class="ok">
        <Icon name="check" />
        <span>
          <NamingExampleIo :f="f" :v="v" :out="out" />
          <span v-if="why" class="rx-why">{{ why }}</span>
        </span>
      </li>
      <li v-for="([f, v, code, why], i) in R.bad" :key="'no' + i" class="no">
        <Icon name="x" />
        <span>
          <NamingExampleIo :f="f" :v="v" out="" />
          <span class="rx-why"><span class="rx-ec">{{ code }}</span> {{ why }}</span>
        </span>
      </li>
    </ul>
    <p class="rx-used">
      <template v-if="used.length">在用的：<template v-for="(r, i) in used" :key="r.id">{{ i ? '、' : '' }}<a class="mono nobr" :href="`#/repositories/${r.id}`">{{ r.name }}</a></template></template>
      <template v-else>还没有这种类型的制品库</template>
    </p>
  </div>
</template>
