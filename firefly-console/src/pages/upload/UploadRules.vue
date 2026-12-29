<script setup lang="ts">
// 命名规则卡片（静态页的 rulesCard()，画在 #up-rules 里）：制品名 = 上传名-版本[.扩展名]，按类型列出能过和不能过的例子。
// 每次 draw() 和切换类型时整块重建；文件名和版本两列不折行，结果列占剩下的宽度，结果里的制品名也是一个整体
import Icon from '../../components/Icon.vue'
import NameUnit from '../../components/NameUnit.vue'
import NoApiTag from '../../components/NoApiTag.vue'
import type { RepoType } from '../../api/artifact'
import { acceptLine, NAMING_COMMON, NAMING_RULES } from '../../lib/naming'
import { useUploadCtl } from './controller'

const props = defineProps<{ t: RepoType }>()
const up = useUploadCtl()
const TYPES: RepoType[] = ['JAVA', 'GOLANG', 'PYTHON']
const R = NAMING_RULES[props.t]
</script>

<template>
  <section class="card ux-rules" aria-labelledby="up-rules-t">
    <div class="ux-rules-h">
      <h2 id="up-rules-t" class="card-title">命名规则</h2>
      <span class="help">制品名 = 上传名-版本[.扩展名]</span>
      <NoApiTag tip="没有接口返回命名规则；这里按 ArtifactNaming 写死在页面上" />
      <div class="seg sm" role="group" aria-label="按类型查看">
        <button
          v-for="x in TYPES"
          :key="x"
          type="button"
          :data-rule="x"
          :aria-pressed="x === t"
          @click="up.pickRule(x)"
        >{{ x }}</button>
      </div>
    </div>
    <p class="help">{{ `${t} 制品库${acceptLine(t)}。${R.note}` }}</p>
    <div class="ux-rtw">
      <table class="ux-rt">
        <thead>
          <tr>
            <th>文件名</th>
            <th>版本</th>
            <th>结果</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="([f, v, out, why], i) in R.ok" :key="'ok' + i" class="ok">
            <td class="ux-f">{{ f }}</td>
            <td class="ux-v">{{ v }}</td>
            <td class="ux-r">
              <Icon name="check" />
              <NameUnit :n="out" />
              <span v-if="why" class="rx-why">{{ why }}</span>
            </td>
          </tr>
          <tr v-for="([f, v, code, why], i) in R.bad" :key="'bad' + i" class="no">
            <td class="ux-f">{{ f }}</td>
            <td class="ux-v">{{ v }}</td>
            <td class="ux-r">
              <Icon name="x" />
              <span class="rx-ec">{{ code }}</span>
              <span v-if="why" class="rx-why">{{ why }}</span>
            </td>
          </tr>
          <tr v-for="([f, v, code, why], i) in NAMING_COMMON" :key="'common' + i" class="no">
            <td class="ux-f">{{ f }}</td>
            <td class="ux-v">{{ v }}</td>
            <td class="ux-r">
              <Icon name="x" />
              <span class="rx-ec">{{ code }}</span>
              <span class="rx-why" v-html="`${why}（三种类型都一样）`"></span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>
