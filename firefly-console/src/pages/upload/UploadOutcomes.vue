<script setup lang="ts">
// 第 3 步的三种结果（静态页的 outcomeCards()）：新制品 201、覆盖 SNAPSHOT 200、正式版本已存在 409，标出这次会是哪一种；
// 制品名冲突另外说明。结果来自 GET …/artifacts/{artifactName}：还在查（或者没查到）时三张都不标。
// 输入时的 refreshLive() 整块换掉它（静态页用 outerHTML），查到结果时内容变了才换，所以卡片切换时没有过渡
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import NobrText from '../../components/NobrText.vue'
import { fmtSize } from '../../lib/format'
import type { OutcomeView } from './controller'

const props = defineProps<{ v: OutcomeView }>()
// 这一张是这次的结果就高亮，已经能判断出结果时其余几张变淡
const cls = (kind: 'new' | 'over' | 'exists'): string[] => ['ux-oc', kind, props.v.k === kind ? 'on' : props.v.k ? 'dim' : '']
const cur = (kind: 'new' | 'over' | 'exists'): 'true' | undefined => (props.v.k === kind ? 'true' : undefined)
</script>

<template>
  <div class="ux-oc-wrap">
    <div class="ux-oc-top">
      <span class="mini-title">上传之后会怎样</span>
      <ApiTag m="GET" path="…/artifacts/{artifactName}" :svc="9998" note="上传前预判：404 是新制品" />
    </div>
    <div class="ux-ocs" role="list">
      <div :class="cls('new')" role="listitem" :aria-current="cur('new')">
        <div class="ux-oc-h">
          <Icon name="plus" />
          <b>新制品</b>
        </div>
        <div class="ux-oc-c">201 Created</div>
        <p>这个制品名还不存在，返回 <code>overwritten = false</code>。{{ v.res && v.k === 'new' ? (v.res.snapshot ? '它是 SNAPSHOT，之后可以被覆盖。' : '它是正式版本，传上去就不能再改。') : '' }}</p>
        <span v-if="v.k === 'new'" class="ux-pick">这次会是这一种</span>
      </div>
      <div :class="cls('over')" role="listitem" :aria-current="cur('over')">
        <div class="ux-oc-h">
          <Icon name="retry" />
          <b>同名 SNAPSHOT 覆盖</b>
        </div>
        <div class="ux-oc-c">200 OK</div>
        <p v-if="v.k === 'over' && v.ex">原地替换，返回 <code>overwritten = true</code>。旧内容 {{ fmtSize(v.ex.sizeBytes) }} · {{ v.ex.sha256.slice(0, 8) }}… 不保留；已经选中旧内容、还没部署的执行会以 <code>ARTIFACT_OVERWRITTEN</code> 失败。</p>
        <p v-else>原地替换内容，返回 <code>overwritten = true</code>，旧内容不保留。</p>
        <span v-if="v.k === 'over'" class="ux-pick">这次会是这一种</span>
      </div>
      <div :class="cls('exists')" role="listitem" :aria-current="cur('exists')">
        <div class="ux-oc-h">
          <Icon name="lock" />
          <b>同名正式版本</b>
        </div>
        <div class="ux-oc-c">409 Conflict</div>
        <p><code>ARTIFACT_ALREADY_EXISTS</code>：内容相同也不能再传，请换一个版本号。</p>
        <span v-if="v.k === 'exists'" class="ux-pick">这次会是这一种</span>
      </div>
    </div>
    <div v-if="v.k === 'conflict' && v.ex" class="outcome bad" style="margin-top:10px">
      <Icon name="x" />
      <div><b>制品名冲突</b>（409 ARTIFACT_NAME_CONFLICT）：同名制品 <NobrText :text="v.ex.artifactName" /> 来自另一种上传名和版本的组合。请改文件名或版本。</div>
    </div>
    <p v-if="!v.res" class="help" style="margin-top:8px">选好文件、填上版本后，这里会标出这次是哪一种。</p>
  </div>
</template>
