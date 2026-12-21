<script setup lang="ts">
// 制品详情（静态页的 pageArtifact）：接下来能做什么、基本信息、存储位置和用过它的执行。
// 这一页没有 watch：所有内容在打开页面时算一次，之后不再变——比如“用过它的执行”里的状态，模拟执行走到下一步也不更新
import ApiTag from '../components/ApiTag.vue'
import BytesText from '../components/BytesText.vue'
import CmdBlock from '../components/CmdBlock.vue'
import CopyBtn from '../components/CopyBtn.vue'
import CopyLine from '../components/CopyLine.vue'
import FileName from '../components/FileName.vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import NotFoundView from '../components/NotFoundView.vue'
import ObjectPath from '../components/ObjectPath.vue'
import PageActions from '../components/PageActions.vue'
import RelBadge from '../components/RelBadge.vue'
import StChip from '../components/StChip.vue'
import { fmtDay, fmtSize, fmtTime, rel } from '../lib/format'
import { attemptZh } from '../mock/constants'
import { artifactsOf, byUploadedDesc, findRepo, pipelineById, snapshotDrift, usedBy } from '../mock/derived'
import { versionSuggestions } from '../mock/naming'
import { extOf, pipesFor } from '../mock/repos'
import type { Artifact, Pipeline, Repo } from '../mock/types'
import { apiRef, usePage } from '../shell/page'
import { selectableRank } from './repositories/rank'

const props = defineProps<{ repoKey: string; name: string }>()
const r = findRepo(props.repoKey)
const a = r && artifactsOf(r).find((x) => x.artifactName === props.name)
usePage(() => (r && a
  ? { title: a.artifactName, nav: 'repo-' + r.seq, crumbs: [['制品库', '#/repositories'], [r.name, `#/repositories/${r.seq}`], [a.artifactName]], api: { level: 'yes', title: '制品详情', uses: [[apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts/{artifactName}', 9998), '列表里的 8 个字段'], [apiRef('GET', '/api/artifacts/repositories/{repositoryId}', 9998), 'bucket 和库名，用来拼对象路径'], [apiRef('GET', '/api/pipelines/{pipelineId}/selectable-artifacts'), '某条流水线能不能选到它：在不在最近 100 个之内']], missing: ['没有扩展名、ETag、VersionId 和对象 key', '没有首次上传时间和 SNAPSHOT 的历史', '没有使用过它的执行，也不知道哪些流水线指向这个库', '没有对外的下载接口，也不能删除或修改'] } }
  : { title: '找不到页面', nav: '', crumbs: [['找不到页面']] }))

// 页面上的内容在打开页面时一次算好（静态页 pageArtifact 拼 HTML 的那一刻），模板只读这些普通的值
function build(r: Repo, a: Artifact) {
  const rank = artifactsOf(r).slice().sort(byUploadedDesc).indexOf(a) + 1
  const ext = extOf(r.type, a.artifactName)
  const sug = versionSuggestions(r, a.uploadName)
  const pickable = rank <= 100
  // 限定了上传名的流水线只在同一个上传名里数，库里排在 100 名之外的制品，对它们来说可能还在范围里
  const pipes = pipesFor(r, a).map((p) => {
    const pr = selectableRank(p, a)
    return { id: p.id, name: p.name, uploadName: p.originInfo.uploadName, pr, ok: pr >= 1 && pr <= 100 }
  })
  const restrictedOk = pipes.some((p) => p.uploadName && p.ok)
  // 用过它的执行：状态、重试次数和“旧内容”都是打开页面那一刻的
  const used = usedBy(r, a.artifactName).map((b) => ({ id: b.id, status: b.status, pipelineName: (pipelineById(b.pipelineId) as Pipeline).name, drift: !!snapshotDrift(b), attempt: attemptZh(b.executionAttempt), day: fmtDay(b.createdAt) }))
  return {
    rank, ext, pickable, pipes, used,
    next: sug && sug.next ? sug.next : '',
    path: `${r.bucket}/${r.name}/${a.artifactName}`,
    sumCmd: `echo "${a.sha256}  ${a.artifactName}" | sha256sum -c -`,
    lede: `${a.snapshot ? 'SNAPSHOT 版本：同名上传会原地覆盖它，旧内容不会保留。' : '正式版本：不能覆盖，同名上传会得到 409。'}上传于 ${fmtTime(a.uploadedAt)}，${rel(a.uploadedAt)}。`,
    check: pickable ? `在库里最近 100 个制品之内（第 ${rank} 新），不限上传名的流水线可以选它。` : `不在库里最近 100 个制品之内（第 ${rank} 新），不限上传名的流水线选不到它。${restrictedOk ? '限定了上传名的流水线只在同一个上传名里数，下面标着能选的还可以用它触发。' : '制品还在，只是不能再用来触发。'}`,
    uploadHref: `#/upload?repository=${r.seq}&uploadName=${encodeURIComponent(a.uploadName)}`,
  }
}
const v = r && a ? build(r, a) : null
</script>

<template>
  <template v-if="r && a && v">
    <PageActions>
      <a class="btn primary" :href="v.uploadHref">
        <Icon name="upload" />
        <span class="lbl-t">上传新版本</span>
      </a>
    </PageActions>
    <header class="ph">
      <div class="ph-eyebrow">
        <a href="#/repositories">制品库</a>
        <span class="dim">/</span>
        <a class="mono" :href="`#/repositories/${r.seq}`">{{ r.name }}</a>
      </div>
      <h1 class="ph-title">
        <FileName :name="a.artifactName" :upload-name="a.uploadName" />
        <RelBadge :a="a" />
        <ApiTag m="GET" path="…/artifacts/{artifactName}" :svc="9998" />
      </h1>
      <p class="ph-lede">{{ v.lede }}</p>
    </header>
    <section class="card nx" aria-labelledby="nx-t">
      <h2 class="card-title" id="nx-t">接下来</h2>
      <div :class="['nx-check', { no: !v.pickable }]">
        <Icon :name="v.pickable ? 'check' : 'alert'" />
        <div>{{ v.check }}<span class="t2">流水线只能从所在制品库最近上传的 100 个制品里选；有上传名限制的流水线，只在同一个上传名里数，每条流水线能不能选它看下面。<ApiTag m="GET" path="…/artifacts?page=1&size=100" :svc="9998" note="按上传时间倒序读库里的前 100 个，得到它在整个库里的名次" /></span></div>
      </div>
      <h3 class="nx-sub">能选它的流水线 <NoApiTag tip="制品库服务不知道哪些流水线引用了它，GET /pipeline 不返回 originInfo，也没有流水线列表；这里只是控制台自己记下的" /><ApiTag m="GET" path="/api/pipelines/{pipelineId}/selectable-artifacts" :svc="9999" note="按流水线读可选范围，total 不超过 100" /></h3>
      <ul v-if="v.pipes.length" class="nx-list">
        <li
          v-for="p in v.pipes"
          :key="p.id"
          :class="['nx-item', p.ok ? 'go' : 'off']"
          :data-kbd-row="p.ok ? `nx-p${p.id}` : undefined"
        >
          <span class="nx-ico">
            <Icon name="play" />
          </span>
          <div style="min-width:0">
            <div class="nx-t">用它触发 <span class="mono">{{ p.name }}</span></div>
            <div class="nx-d">
              <template v-if="p.uploadName">只选上传名 <span class="mono">{{ p.uploadName }}</span>{{ ` · ${p.ok ? `在它的可选范围里第 ${p.pr} 新` : '不在它最近的 100 个之内，选不到'}` }}</template>
              <template v-else>{{ `库里的制品都能选 · ${p.ok ? `在它的可选范围里第 ${p.pr} 新` : '不在它最近的 100 个之内，选不到'}` }}</template>
            </div>
          </div>
          <a
            v-if="p.ok"
            class="btn sm primary"
            :href="`#/pipelines/trigger?pipeline=${p.id}&artifact=${encodeURIComponent(a.artifactName)}`"
            data-kbd-open
          ><Icon name="play" />用它触发</a>
        </li>
      </ul>
      <p v-else class="help">还没有流水线指向这个库或这个上传名。<a :href="`#/pipelines/new?repository=${r.seq}`">用它新建一条流水线</a></p>
      <h3 class="nx-sub">其他</h3>
      <ul class="nx-list">
        <li class="nx-item" data-kbd-row="nx-upload">
          <span class="nx-ico">
            <Icon name="upload" />
          </span>
          <div style="min-width:0">
            <div class="nx-t">上传 <span class="mono">{{ a.uploadName }}</span> 的新版本</div>
            <div class="nx-d">
              <template v-if="v.next">建议版本 <span class="mono">{{ v.next }}</span>；正式版本不能覆盖，SNAPSHOT 可以</template>
              <template v-else>正式版本不能覆盖，SNAPSHOT 可以</template>
            </div>
          </div>
          <a class="btn sm" :href="v.uploadHref" data-kbd-open><Icon name="upload" />上传</a>
        </li>
        <li class="nx-item off">
          <span class="nx-ico">
            <Icon name="download" />
          </span>
          <div style="min-width:0">
            <div class="nx-t">下载 <NoApiTag tip="只有内部接口 POST /internal/…/download-url 能拿到预签名地址，不能开放给浏览器" /></div>
            <div class="nx-d">下载地址只对内部服务开放，后端暂无对外下载接口。部署时实例用预签名地址直接从 TOS 下载；可以用下面的 SHA-256 核对手里的文件。</div>
          </div>
          <button type="button" class="btn sm" disabled title="下载地址只对内部服务开放，后端暂无对外下载接口"><Icon name="download" />下载</button>
        </li>
      </ul>
    </section>
    <section class="card pad" style="margin-top:16px">
      <h2 class="card-title">基本信息</h2>
      <dl class="dl" style="margin-top:12px">
        <div class="">
          <dt>制品名<code>artifactName</code></dt>
          <dd>
            <span class="copyline">
              <FileName :name="a.artifactName" :upload-name="a.uploadName" />
              <CopyBtn :text="a.artifactName" />
            </span>
          </dd>
        </div>
        <div class="">
          <dt>上传名<code>uploadName</code></dt>
          <dd>
            <span class="mono">{{ a.uploadName }}</span>
          </dd>
        </div>
        <div class="">
          <dt>版本<code>version</code></dt>
          <dd>
            <span class="mono">{{ a.version }}</span>
          </dd>
        </div>
        <div class="">
          <dt>SNAPSHOT<code>snapshot</code></dt>
          <dd>
            <template v-if="a.snapshot"><span class="mono">true</span> · 可以被覆盖</template>
            <template v-else><span class="mono">false</span> · 正式版本</template>
          </dd>
        </div>
        <div class="">
          <dt>大小<code>sizeBytes</code></dt>
          <dd>{{ fmtSize(a.sizeBytes) }} <span class="t2">· <BytesText :n="a.sizeBytes" /></span></dd>
        </div>
        <div class="">
          <dt>扩展名<code>由制品名推导</code></dt>
          <dd>
            <template v-if="v.ext"><span class="mono">{{ v.ext }}</span>{{ ` · ${v.ext === 'tar.gz' || v.ext === 'zip' ? '部署时解包' : '部署时作为单个文件放置'}` }}</template>
            <span v-else class="t2">无（GOLANG 二进制）</span>
          </dd>
        </div>
        <div class="full">
          <dt>SHA-256<code>sha256</code></dt>
          <dd>
            <CopyLine :text="a.sha256" />
          </dd>
        </div>
        <div class="">
          <dt>上传时间<code>uploadedAt</code></dt>
          <dd>{{ fmtTime(a.uploadedAt, true) }}<br><span class="t2 mono" style="font-size:12px">{{ a.uploadedAt }}</span></dd>
        </div>
        <div class="">
          <dt>上传人<code>uploadedBy</code></dt>
          <dd>
            <span class="t2">空（还没有身份来源）</span>
          </dd>
        </div>
      </dl>
    </section>
    <section class="card pad" style="margin-top:16px">
      <h2 class="card-title">存储位置</h2>
      <div class="path-row">
        <div class="path">
          <ObjectPath :bucket="r.bucket" :repo-name="r.name" :artifact-name="a.artifactName" />
        </div>
        <CopyBtn :text="v.path" label="复制对象路径" />
      </div>
      <p class="help" style="margin-top:8px">TOS key 是 <code class="nobr">{{ r.name }}/{{ a.artifactName }}</code>。接口不返回 key、ETag 或 VersionId，这个路径是用 bucket、库名和制品名拼出来的。</p>
      <h3 class="mini-title" style="margin-top:18px">下载后自己核对</h3>
      <CmdBlock :text="v.sumCmd" />
    </section>
    <section class="sec">
      <div class="sec-head">
        <h2 class="sec-title">用过它的执行 <NoApiTag tip="没有接口列出使用某个制品的执行或流水线" /></h2>
        <span v-if="a.snapshot" class="sec-sub">SNAPSHOT 会被覆盖：标着“旧内容”的执行，用的是覆盖之前的那一份。</span>
      </div>
      <div v-if="v.used.length" class="list">
        <a v-for="b in v.used" :key="b.id" class="li ov-row" :href="`#/builds/${b.id}`" :data-kbd-row="'used-' + b.id">
          <span>
            <StChip :s="b.status" />
          </span>
          <div style="min-width:0">
            <div class="li-title">
              <span class="ell">{{ b.pipelineName }}</span>
              <span class="id">#{{ b.id }}</span>
              <span v-if="b.drift" class="pill used-old" title="这次执行冻结的大小和 SHA-256 和现在的内容不同">旧内容</span>
            </div>
            <div class="li-line">{{ b.attempt }}</div>
          </div>
          <span class="ov-time">{{ b.day }}</span>
        </a>
      </div>
      <div v-else class="card empty" style="padding:30px 20px">
        <p>还没有执行用过它。</p>
      </div>
    </section>
  </template>
  <!-- 库在、制品不在：返回这个库的入口，导航树里高亮制品库列表 -->
  <NotFoundView
    v-else-if="r"
    :path="`/repositories/${repoKey}/artifacts/${name}`"
    :nav="'repo-' + r.seq"
    :back="[`回到 ${r.name}`, `#/repositories/${r.seq}`]"
    :crumbs="[['制品库', '#/repositories'], [r.name, `#/repositories/${r.seq}`], ['找不到制品']]"
  >制品库 <span class="mono">{{ r.name }}</span> 里没有叫 <span class="mono">{{ name }}</span> 的制品（ARTIFACT_NOT_FOUND）。制品名区分大小写，点号也要完全一致。</NotFoundView>
  <NotFoundView v-else :path="`/repositories/${repoKey}/artifacts/${name}`">没有叫 <span class="mono">{{ name }}</span> 的制品（ARTIFACT_NOT_FOUND）。制品名区分大小写，点号也要完全一致。</NotFoundView>
</template>
