<script setup lang="ts">
// 制品库详情（静态页的 pageRepo）：头部、三个指标卡片、按制品名或版本筛选的制品列表。
// 打开页面时读：这个制品库、库里的全部制品（每页 100 个，读完所有页；筛选、上传名和排序都在页面里做），以及流水线服务的流水线列表
// （被流水线使用；次要的数据源，最多等 4 秒，读不到时这张卡片说明流水线服务没有响应）。
// 这一页没有 watch：头部和指标卡片只在打开页面时算一次；列表只在页面出现和筛选、上传名、排序变化时重画（静态页的 draw()）
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { getRepository, listAllArtifacts, type Artifact, type Repo, type RepoType } from '../api/artifact'
import { attempt, isNotFound, SECONDARY_TIMEOUT_MS } from '../api/http'
import { listAllPipelines, type ArtifactPipelineSummary } from '../api/pipeline'
import ApiTag from '../components/ApiTag.vue'
import CmdBlock from '../components/CmdBlock.vue'
import CopyLine from '../components/CopyLine.vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import NotFoundView from '../components/NotFoundView.vue'
import PageActions from '../components/PageActions.vue'
import RelBadge from '../components/RelBadge.vue'
import ServiceErrorView from '../components/ServiceErrorView.vue'
import TypeBadge from '../components/TypeBadge.vue'
import { acceptText } from '../lib/constants'
import { fmtDay, fmtSize, fmtTime, rel, shortSha } from '../lib/format'
import { NAMING_RULES } from '../lib/naming'
import { curlUpload, pipesFor, sampleFile } from '../lib/repos'
import { apiRef, usePage, usePageSignal, type ApiAnnotation } from '../shell/page'
import { localNotFound, repoKeyOk } from './repositories/keys'

// 路由参数是制品库的 id（UUID）
const props = defineProps<{ repoKey: string }>()
const key = props.repoKey
const API: ApiAnnotation = {
  level: 'yes', title: '制品列表',
  uses: [
    [apiRef('GET', '/api/artifacts/repositories/{repositoryId}', 9998), '头部：名称、类型、bucket、描述'],
    [apiRef('GET', '/api/artifacts/repositories/{repositoryId}/artifacts?page=&size=', 9998), '按上传时间倒序的全部制品（每页 100 个，读完所有页），total 就是制品数；筛选、上传名和排序都在页面里做'],
    [apiRef('GET', '/api/pipelines?page=&size='), '被流水线使用：制品库来源、originInfo.repositoryId 是这个库的流水线'],
  ],
  missing: ['只能按 uploadName 精确筛选，没有模糊搜索、SNAPSHOT 筛选和排序参数', '没有接口列出去重后的上传名，上传名的个数和筛选按钮要翻完所有页才能得到', '流水线列表不能按制品库筛选：被流水线使用要读出全部流水线再在页面里找', '列表项没有扩展名、首次上传时间和上传人，也看不出哪些在流水线可选的 100 个之内'],
}

// 读到的制品库。读到之前（骨架期间）页面信息只用地址里的 id；找不到时由 NotFoundView 盖住
const found = shallowRef<Repo | null>(null)
usePage(() => {
  const r = found.value
  return r
    ? { title: r.name, nav: 'repo-' + r.id, crumbs: [['制品库', '#/repositories'], [r.name]], api: API }
    : { title: `制品库 · ${key.slice(0, 8)}`, nav: 'repo-' + key, crumbs: [['制品库', '#/repositories'], [key.slice(0, 8)]], api: API }
})

// pipes 为 null：流水线服务没有响应
async function load(signal: AbortSignal): Promise<{ r: Repo; arts: Artifact[]; pipes: ArtifactPipelineSummary[] | null }> {
  if (!repoKeyOk(key)) throw localNotFound('ARTIFACT_REPOSITORY_NOT_FOUND')
  // 流水线服务是次要的：和制品库服务同时开始读，最多等 4 秒
  const pipelinesP = attempt(() => listAllPipelines({ signal, timeoutMs: SECONDARY_TIMEOUT_MS }))
  const [r, arts] = await Promise.all([getRepository(key, { signal }), listAllArtifacts(key, {}, { signal })])
  const pl = await pipelinesP
  return { r, arts, pipes: pl.ok ? pipesFor(pl.value, r.id) : null }
}
const signal = usePageSignal()
const res = await attempt(() => load(signal))
// 找到的制品库（没有时是 null）；读取失败、又不是“制品库不存在”的 404 时显示 ServiceErrorView
const r = res.ok ? res.value.r : null
found.value = r
const serviceError = !res.ok && !isNotFound(res.error, 'ARTIFACT_REPOSITORY_NOT_FOUND') ? res.error : null

// 指标卡片和上传名按钮：打开页面时算一次，之后不变（静态页的 kpis 和 names）。ACCEPTED 是“接受的文件”卡片上的值
const ACCEPTED: Record<RepoType, string> = { JAVA: '.jar · .war', GOLANG: 'ELF 可执行文件', PYTHON: '.tar.gz · .zip' }
// 库里的全部制品，按接口的顺序：上传时间倒序（SNAPSHOT 被覆盖后排到最前）
const arts = res.ok ? res.value.arts : []
const names = [...new Set(arts.map((a) => a.uploadName))]
const pipes = res.ok && res.value.pipes ? res.value.pipes.map((p) => ({ id: p.id, name: p.name })) : null
const snaps = arts.filter((a) => a.snapshot).length
const artsSub = arts.length ? `${snaps ? `其中 ${snaps} 个 SNAPSHOT · ` : '全部是正式版本 · '}最近上传 ${fmtDay(arts[0].uploadedAt)}` : '还没有上传过制品'

// 筛选条件只在这个页面里
const st = reactive({ text: '', upload: '', asc: false })
// 列表：记下每个制品在整个库里的名次，再按上传名和关键词筛选
function listOf() {
  const rank = new Map(arts.map((a, i) => [a.artifactName, i]))
  const f = st.text.trim().toLowerCase()
  let items = arts.filter((a) => (!st.upload || a.uploadName === st.upload) && (!f || a.artifactName.toLowerCase().includes(f) || a.version.toLowerCase().includes(f)))
  if (st.asc) items = items.reverse()
  return { total: arts.length, items: items.map((a) => ({ a, idx: rank.get(a.artifactName) ?? 0, href: `#/repositories/${r ? r.id : ''}/artifacts/${encodeURIComponent(a.artifactName)}` })) }
}
const list = shallowRef(listOf())
// 静态页的 draw()：按这一刻的数据和筛选条件整块重画 #ar-list，行和复制按钮都是新生成的（复制按钮刚变成的对勾不会留到重画之后，
// “几分钟前”按重画那一刻算）。draws 每画一次加一，用作列表的 key，Vue 也就每次重新生成
const draws = ref(0)
function draw() {
  list.value = listOf()
  draws.value += 1
}
// 静态页在 mount() 里第一次 draw()（骨架换成页面的那一刻）
if (res.ok && !signal.aborted) onMounted(draw)
// 和静态页的 input 事件一样，每输入一个字（包括输入法组字的过程中）都重新筛选，所以不用 v-model
function onSearch(e: Event) {
  st.text = (e.target as HTMLInputElement).value
  draw()
}
function pickUpload(n: string) {
  st.upload = n
  draw()
}
function toggleSort() {
  st.asc = !st.asc
  draw()
}
function clearFilters() {
  st.text = ''
  st.upload = ''
  draw()
}
</script>

<template>
  <template v-if="r">
    <PageActions>
      <a class="btn" :href="`#/pipelines/new?repository=${r.id}`">
        <Icon name="pipeline" />
        <span class="lbl-t">用它新建流水线</span>
      </a>
      <a class="btn primary" :href="`#/upload?repository=${r.id}`">
        <Icon name="upload" />
        <span class="lbl-t">上传制品</span>
      </a>
    </PageActions>
    <header class="ph">
      <div class="ph-eyebrow">
        <a href="#/repositories">制品库</a>
      </div>
      <h1 class="ph-title">
        <span class="mono-title">{{ r.name }}</span>
        <TypeBadge :t="r.type" />
        <ApiTag m="GET" path="/api/artifacts/repositories/{repositoryId}" :svc="9998" />
      </h1>
      <p class="ph-lede">{{ r.description ? r.description.replace(/[。.]?$/, '。') : '' }}这个库{{ acceptText(r.type) }}。</p>
      <div class="ph-meta">
        <span>ID <CopyLine :text="r.id" :shown="r.id" cls="id" /></span>
        <span>Bucket <span class="mono">{{ r.bucket }}</span></span>
        <span>存储 {{ r.storageType }}</span>
        <span>状态 {{ r.status }}</span>
        <span>创建于 {{ fmtTime(r.createdAt) }}</span>
      </div>
    </header>
    <div class="rx-kpis">
      <div class="card rx-kpi">
        <div class="rx-kl"><Icon name="file" />接受的文件 <NoApiTag tip="类型来自 GET …/repositories/{repositoryId}；各类型接受什么文件没有接口返回，按 ArtifactNaming 写在页面上" label="规则无接口" /></div>
        <div class="rx-kv t">{{ ACCEPTED[r.type] }}</div>
        <div class="rx-ks">{{ NAMING_RULES[r.type].note }}</div>
      </div>
      <div class="card rx-kpi">
        <div class="rx-kl"><Icon name="box" />制品 <ApiTag m="GET" path="…/artifacts?page=&size=100" :svc="9998" note="读 total；去重后的上传名要翻完所有页" /></div>
        <div class="rx-kv">{{ arts.length }}<small>个</small><span class="sep">·</span>{{ names.length }}<small>个上传名</small></div>
        <div class="rx-ks">{{ artsSub }}</div>
      </div>
      <div class="card rx-kpi">
        <div class="rx-kl"><Icon name="pipeline" />被流水线使用 <ApiTag m="GET" path="/api/pipelines" note="制品库来源、originInfo.repositoryId 是这个库的流水线" /></div>
        <div v-if="pipes" class="rx-kv">{{ pipes.length }}<small>条</small></div>
        <div v-else class="rx-kv">—</div>
        <div class="rx-ks">
          <span v-if="!pipes" class="dim">流水线服务没有响应</span>
          <template v-else-if="pipes.length">
            <template v-for="(p, i) in pipes" :key="p.id">{{ i ? '、' : '' }}<a class="mono nobr" :href="`#/pipelines/trigger?pipeline=${p.id}`">{{ p.name }}</a></template>
          </template>
          <template v-else>还没有流水线指向它 · <a :href="`#/pipelines/new?repository=${r.id}`">用它新建一条</a></template>
        </div>
      </div>
    </div>
    <div class="toolbar">
      <label class="inp-wrap">
        <Icon name="search" />
        <input
          class="inp"
          id="ar-q"
          type="search"
          placeholder="按制品名或版本筛选"
          aria-label="筛选制品"
          autocomplete="off"
          :value="st.text"
          @input="onSearch"
        >
      </label>
      <NoApiTag tip="后端只支持按 uploadName 精确筛选，没有模糊搜索" label="模糊搜索无接口" />
      <template v-if="names.length > 1">
        <div class="chips" role="group" aria-label="按上传名筛选">
          <button type="button" class="chip" data-up="" :aria-pressed="st.upload === ''" @click="pickUpload('')">全部</button>
          <button
            v-for="n in names"
            :key="n"
            type="button"
            class="chip mono"
            :data-up="n"
            :aria-pressed="st.upload === n"
            @click="pickUpload(n)"
          >{{ n }}</button>
        </div>
        <ApiTag m="GET" path="…/artifacts?uploadName=" :svc="9998" note="接口也能按上传名精确筛选；页面在读出的全部制品里筛" />
      </template>
      <span class="spacer"></span>
      <button type="button" class="btn sm ghost" id="ar-sort" @click="toggleSort"><Icon name="sort" />{{ st.asc ? '最早上传在前' : '最新上传在前' }}</button>
      <NoApiTag tip="接口顺序固定为上传时间倒序，没有排序参数" label="排序无接口" />
      <span class="count" id="ar-count">{{ list.items.length }} / {{ list.total }} 个制品</span>
    </div>
    <div id="ar-list">
      <div v-if="!list.total" :key="'a' + draws" class="card empty">
        <div class="em-ico">
          <Icon name="box" />
        </div>
        <h3>这个制品库还没有制品</h3>
        <p>上传第一个文件后，它会出现在这里。这个库{{ acceptText(r.type) }}。</p>
        <div style="max-width:640px;margin:18px auto 0;text-align:left">
          <CmdBlock :text="curlUpload(r.id, '1.0.0', sampleFile(r.type), '')" />
        </div>
        <div class="row">
          <a class="btn primary" :href="`#/upload?repository=${r.id}`"><Icon name="upload" />上传制品</a>
        </div>
      </div>
      <div v-else-if="!list.items.length" :key="'b' + draws" class="card empty">
        <div class="em-ico">
          <Icon name="search" />
        </div>
        <h3>没有匹配的制品</h3>
        <p>换个关键词，或者清除筛选。</p>
        <div class="row">
          <button type="button" class="btn" data-act="clear" @click="clearFilters">清除筛选</button>
        </div>
      </div>
      <div v-else :key="'c' + draws" class="rx-alist">
        <div class="list">
          <div
            v-for="{ a, idx, href } in list.items"
            :key="a.artifactName"
            class="li rx-arow"
            :data-kbd-row="'ra-' + a.artifactName"
          >
            <span class="f-ico">
              <Icon name="file" />
            </span>
            <div style="min-width:0">
              <div class="li-title">
                <a class="rx-aname" :href="href" data-kbd-open :title="a.artifactName">{{ a.artifactName }}</a>
                <RelBadge :a="a" />
              </div>
              <div class="li-line">上传名 <span class="mono">{{ a.uploadName }}</span> · 版本 <span class="mono">{{ a.version }}</span>{{ idx >= 100 ? ' · 不在库里最近 100 个之内，不限上传名的流水线选不到' : '' }}</div>
            </div>
            <span class="ar-size num">{{ fmtSize(a.sizeBytes) }}</span>
            <span class="ar-sha">
              <CopyLine :text="a.sha256" :shown="shortSha(a.sha256)" cls="id" />
            </span>
            <span class="ar-time">
              <span>{{ fmtDay(a.uploadedAt) }}</span>
              <span class="t2">{{ rel(a.uploadedAt) }}</span>
            </span>
            <span class="ar-acts">
              <a class="btn sm" :href="href">详情</a>
              <a
                class="btn icon sm ghost"
                :href="`#/upload?repository=${r.id}&uploadName=${encodeURIComponent(a.uploadName)}`"
                :aria-label="`上传 ${a.uploadName} 的新版本`"
                :title="`上传 ${a.uploadName} 的新版本`"
              >
                <Icon name="upload" />
              </a>
            </span>
          </div>
        </div>
      </div>
    </div>
    <p class="help" style="margin-top:16px">流水线只能选可选范围里最近上传的 100 个制品：不限上传名的流水线按整个库数，限定了上传名的只在同一个上传名里数。更早的制品仍然保留在这里。制品不能删除；SNAPSHOT 可以被同名上传覆盖，覆盖后会排到最前面。</p>
  </template>
  <!-- 读不到（制品库服务没有响应、超时、出错）：不是“没有这个制品库”的 404 -->
  <ServiceErrorView v-else-if="serviceError" :error="serviceError" :nav="'repo-' + repoKey" :crumbs="[['制品库', '#/repositories'], ['读不到数据']]" />
  <NotFoundView v-else :path="`/repositories/${repoKey}`">没有找到制品库 <span class="mono">{{ repoKey }}</span>（ARTIFACT_REPOSITORY_NOT_FOUND）。它可能已经被删除了。</NotFoundView>
</template>
