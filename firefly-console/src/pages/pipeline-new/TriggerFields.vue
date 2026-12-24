<script setup lang="ts">
// 触发源这一块（静态页的 triggerHtml）：触发来源三选一，下面是制品库或 GitHub 的设置。
// 页面重画这一块（换触发来源、触发模式、分支匹配、监听的事件，套用模板，清空草稿）时整块重新创建；
// 单选框和复选框的变化由页面在表单上统一处理（静态页表单上的 change 监听）。
// 和静态页拼 HTML 一样，结构、输入框的值和勾选按创建时的表单（f0）画，之后不再改；错误、PR 动作的说明和上传名按钮的
// 选中状态是静态页原地更新的，跟着表单走
import { computed } from 'vue'
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import NoApiTag from '../../components/NoApiTag.vue'
import SelWrap from '../../components/SelWrap.vue'
import type { IconName } from '../../lib/icons'
import CountSpan from './CountSpan.vue'
import { usePnx } from './ctx'
import { htmlText, vInitAttr } from './html'
import { PNX_REPOS, PR_ACTIONS, prOn, type PnxForm } from './pnx'
import UploadChips from './UploadChips.vue'

const { F, gen, linkNote, errOf, inv } = usePnx()
const f0: PnxForm = JSON.parse(JSON.stringify(F))
// 下拉框里的制品库在重画时取一次：打开页面时读到的制品库列表（新建的排在前面）。列表没读到时下拉框是空的，下面说明为什么。
// 表单里的库不在列表里时（草稿里原来选的库已经不在了，见 pnx.ts 的 pnxRepoFix）最前面多一项“请选择一个制品库”并选中它，
// 下拉框显示的就是要发送的（没有选库），不会显示成列表里的第一个
const repos = PNX_REPOS.list || []
const down = !PNX_REPOS.list
const unpicked = repos.length > 0 && !repos.some((r) => r.id === f0.artifact.repositoryId)
const CHOICES: Array<{ v: string; icon: IconName; t: string; d: string; legacy?: boolean }> = [
  { v: 'ARTIFACT', icon: 'box', t: '制品库', d: '每次运行前挑一个制品来部署，可以包含部署任务。' },
  { v: 'GITHUB', icon: 'branch', t: 'GitHub', d: '仓库有推送或 PR 时自动运行，也能手动触发。' },
  { v: 'VOLCANO', icon: 'cloud', t: 'Volcano', d: '只存明文 AK/SK 的旧来源，不再新建。', legacy: true },
]
const MODELS = [['AUTOMATIC', '自动'], ['MANUAL', '只手动']] as const
const MATCHES = [['ACCURATE', '精确'], ['PREFIX', '前缀']] as const
const EVENTS = ['push', 'pull_request']
// PR 动作下面的说明（静态页的 praNote）：没有监听 pull_request 时不发送 pullRequestActions；PR 动作一个都不选时后端照样
// 保存空列表，之后 PR 事件永远不会触发这条流水线，这是页面的提醒，不是后端规则
const praNote = computed(() => (!prOn(F.github) ? 'off' : F.github.pullRequestActions.length ? 'some' : 'none'))
</script>

<template>
  <div class="field">
    <span class="lbl">触发来源 <code>triggerOrigin</code></span>
    <div class="choices c3" role="radiogroup" aria-label="触发来源">
      <label v-for="c in CHOICES" :key="c.v" class="choice col">
        <input
          type="radio"
          name="f-origin"
          :value="c.v"
          data-origin-f
          :checked="f0.triggerOrigin === c.v"
          :disabled="c.legacy"
        >
        <span class="ch-row">
          <span class="ch-ico">
            <Icon :name="c.icon" />
          </span>
          <span class="ch-t">{{ c.t }}<span v-if="c.legacy" class="pill legacy">旧版</span></span>
        </span>
        <span class="ch-d">{{ c.d }}</span>
      </label>
    </div>
  </div>
  <div style="margin-top:20px">
    <template v-if="f0.triggerOrigin === 'ARTIFACT'">
      <div class="grid2">
        <div class="field">
          <label class="lbl" for="f-repo">制品库 <code>repositoryId</code></label>
          <SelWrap>
            <select class="sel" id="f-repo" data-f="artifact.repositoryId" :aria-invalid="inv('artifact.repositoryId')">
              <option v-if="unpicked" value="" selected disabled>请选择一个制品库</option>
              <option v-for="r in repos" :key="r.id" :value="r.id" :selected="r.id === f0.artifact.repositoryId">{{ r.name }}（{{ r.type }}）</option>
            </select>
          </SelWrap>
          <div class="field-foot">
            <span class="err" data-err="artifact.repositoryId">{{ errOf('artifact.repositoryId') }}</span>
          </div>
          <p v-if="down" class="help">制品库服务没有响应，现在列不出制品库；GitHub 和旧版来源不受影响。</p>
          <p v-if="linkNote" class="help pnx-link">
            <template v-if="linkNote.found">已按链接选好制品库 <b class="mono">{{ linkNote.name }}</b>（{{ linkNote.type }}）。</template>
            <template v-else>链接里的制品库 <span class="mono">{{ htmlText(linkNote.key) }}</span> 不存在（ARTIFACT_REPOSITORY_NOT_FOUND），保留了原来的选择。</template>
          </p>
          <p class="help">创建后就固定下来，不能更换。<ApiTag m="GET" path="/api/artifacts/repositories" :svc="9998" /></p>
        </div>
        <div class="field">
          <label class="lbl" for="f-upload">限定上传名 <code>uploadName</code><span class="opt">可选</span></label>
          <input
            class="inp mono"
            id="f-upload"
            data-f="artifact.uploadName"
            v-init-attr:value="f0.artifact.uploadName"
            placeholder="留空表示库里的全部制品"
            autocomplete="off"
            spellcheck="false"
            :aria-invalid="inv('artifact.uploadName')"
          >
          <div class="field-foot">
            <span class="err" data-err="artifact.uploadName">{{ errOf('artifact.uploadName') }}</span>
          </div>
          <div class="chips" id="f-chips" :key="gen.chips">
            <UploadChips />
          </div>
        </div>
      </div>
      <div class="callout" style="margin-top:18px">
        <Icon name="info" />
        <div class="co-d">制品库来源只能手动触发，所以固定发送 <code>triggerModel: MANUAL</code>。<code>triggerMatch</code> 虽然必填但不会用到，按 <code>ACCURATE</code> 发送；<code>branchPattern</code> 会被忽略，不发送。</div>
      </div>
    </template>
    <template v-else>
      <div class="grid2">
        <div class="field">
          <span class="lbl">触发模式 <code>triggerModel</code></span>
          <div class="seg" role="radiogroup">
            <label v-for="[v, t] in MODELS" :key="v" class="seg-opt"><input type="radio" name="f-model" :value="v" data-model :checked="f0.triggerModel === v">{{ t }}</label>
          </div>
          <p class="help">自动：收到匹配的 webhook 事件就运行。无论选哪种，都可以手动触发。</p>
        </div>
        <div class="field">
          <label class="lbl" for="f-sub">仓库订阅 <code>subscriptionId</code><NoApiTag tip="没有列出 GitHub 订阅的接口；只有创建订阅的 PUT 会返回 subscriptionId" label="需手动填写" /></label>
          <input
            class="inp mono"
            id="f-sub"
            data-f="github.subscriptionId"
            v-init-attr:value="f0.github.subscriptionId"
            placeholder="创建仓库订阅时返回的 ID"
            autocomplete="off"
            spellcheck="false"
            :aria-invalid="inv('github.subscriptionId')"
          >
          <div class="field-foot">
            <span class="err" data-err="github.subscriptionId">{{ errOf('github.subscriptionId') }}</span>
          </div>
        </div>
      </div>
      <div class="grid2" style="margin-top:18px">
        <div class="field">
          <span class="lbl">监听的事件 <code>events</code><span class="opt">可选</span></span>
          <div class="checks">
            <label v-for="ev in EVENTS" :key="ev" class="check">
              <input type="checkbox" :data-ev="ev" :checked="f0.github.events.includes(ev)">
              <code>{{ ev }}</code>
            </label>
          </div>
          <p class="help" id="f-ev-note">
            <template v-if="f0.github.events.length">只监听勾选的事件。</template>
            <template v-else>一个都不选时请求里不带 <code>events</code>，后端按 push 和 pull_request 都监听。</template>
          </p>
          <label class="check"><input type="checkbox" data-ignore :checked="f0.github.ignoreDeletePush">忽略删除分支的 push <code>ignoreDeletePush</code></label>
        </div>
        <div class="field">
          <span class="lbl">PR 动作 <code>pullRequestActions</code></span>
          <div class="checks">
            <label v-for="a in PR_ACTIONS" :key="a" class="check">
              <input
                type="checkbox"
                :data-pra="a"
                :checked="f0.github.pullRequestActions.includes(a)"
                :disabled="!prOn(f0.github)"
              >
              <code>{{ a }}</code>
            </label>
          </div>
          <p class="help" id="f-pra-note">
            <template v-if="praNote === 'off'">没有监听 pull_request，不会发送 <code>pullRequestActions</code>。</template>
            <template v-else-if="praNote === 'some'">只有这些动作的 PR 事件会触发。</template>
            <span v-else class="warn-t" style="white-space:normal">一个动作都没选：后端会原样保存空列表，PR 事件永远不会触发这条流水线。</span>
          </p>
        </div>
      </div>
      <div v-if="f0.triggerModel === 'AUTOMATIC'" class="grid2" style="margin-top:18px">
        <div class="field">
          <span class="lbl">分支匹配 <code>triggerMatch</code></span>
          <div class="seg" role="radiogroup">
            <label v-for="[v, t] in MATCHES" :key="v" class="seg-opt"><input type="radio" name="f-match" :value="v" data-match :checked="f0.triggerMatch === v">{{ t }}</label>
          </div>
          <p class="help">精确：分支名和规则完全相同；前缀：分支名以规则开头。</p>
        </div>
        <div class="field">
          <label class="lbl" for="f-branch">分支规则 <code>branchPattern</code></label>
          <input
            class="inp mono"
            id="f-branch"
            data-f="branchPattern"
            v-init-attr:value="f0.branchPattern"
            :placeholder="f0.triggerMatch === 'PREFIX' ? 'feature/' : 'main'"
            autocomplete="off"
            spellcheck="false"
            :aria-invalid="inv('branchPattern')"
          >
          <div class="field-foot">
            <span class="err" data-err="branchPattern">{{ errOf('branchPattern') }}</span>
            <CountSpan k="branchPattern" />
          </div>
          <p class="help">push 看推送的分支，pull_request 看 PR 的目标分支（base）。</p>
        </div>
      </div>
      <div v-else class="callout" style="margin-top:18px">
        <Icon name="info" />
        <div class="co-d">只手动触发时不需要分支规则，请求里不发送 <code>branchPattern</code>，<code>triggerMatch</code> 按 <code>ACCURATE</code> 发送。</div>
      </div>
    </template>
  </div>
</template>
