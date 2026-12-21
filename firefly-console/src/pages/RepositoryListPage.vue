<script setup lang="ts">
// 制品库列表（静态页的 pageRepos）：每个库一张卡片，按创建时间从新到旧；下面是三种类型分别接受什么文件。
// 这一页没有 watch：卡片、数量和类型卡片是静态页 draw() 画的，只在 mount() 和删除制品库之后按那一刻的数据重画，
// 之间数据变了也不显示（比如在新建制品库等 HeadBucket 时离开、来到这一页，库在这一页出现之后才建好）
import { onMounted, shallowRef } from 'vue'
import ApiTag from '../components/ApiTag.vue'
import Icon from '../components/Icon.vue'
import NoApiTag from '../components/NoApiTag.vue'
import PageActions from '../components/PageActions.vue'
import { esc } from '../lib/esc'
import { CORS_NOTE } from '../mock/constants'
import { ARTIFACTS, REPOS } from '../mock/data'
import { artifactsOf, byUploadedDesc, findRepo, reposByCreated } from '../mock/derived'
import { pipesFor } from '../mock/repos'
import type { RepoType } from '../mock/types'
import { markRedrawnUnderModal } from '../services/modal'
import { toast } from '../services/toast'
import { apiRef, usePage } from '../shell/page'
import { renderTree } from '../shell/tree'
import RepoCard from './repositories/RepoCard.vue'
import TypeRuleCard from './repositories/TypeRuleCard.vue'
import { confirmRepoDelete, explainRepoUndeletable } from './repositories/dialogs'

usePage(() => ({
  title: '制品库', nav: 'repositories', crumbs: [['制品库', '#/repositories'], ['制品库列表']],
  api: { level: 'yes', title: '制品库列表', uses: [[apiRef('GET', '/api/artifacts/repositories?page=&size=', 9998), '名称、类型、描述、bucket、状态、创建时间'], [apiRef('GET', '/api/artifacts/repositories/{id}/artifacts?size=1', 9998), '每行再读一次 total，得到制品数和最近上传；删除前也用它检查是不是空库'], [apiRef('DELETE', '/api/artifacts/repositories/{id}', 9998), '部分支持：只能删除空库，成功返回 204 无响应体，否则 409 ARTIFACT_REPOSITORY_NOT_EMPTY']], missing: ['没有搜索、筛选和排序，顺序固定为创建时间倒序', '列表项里没有制品数、总大小和最近上传时间', '不知道哪些流水线在用某个库：制品库服务不记录引用，GET /pipeline 不返回 originInfo，也没有流水线列表', '没有接口说明三种类型的规则，只能写死在页面上', '没有 totalPages，要用 ceil(total/size) 计算', '删除时不检查哪些流水线还在引用它', CORS_NOTE] },
}))

const TYPES: RepoType[] = ['JAVA', 'GOLANG', 'PYTHON']
// 静态页的 draw()：按这一刻的数据算出库的数量、每张卡片（card(r) 里的制品数、最近上传的制品、引用它的流水线）
// 和每种类型在用的库
function draw() {
  return {
    count: REPOS.length,
    cards: reposByCreated().map((r) => {
      const arts = artifactsOf(r)
      return { r, n: arts.length, last: arts.slice().sort(byUploadedDesc)[0], pipes: pipesFor(r) }
    }),
    types: TYPES.map((t) => ({ t, used: REPOS.filter((r) => r.type === t) })),
  }
}
// 骨架期间在页面外生成 DOM 时先算一次；静态页在 mount() 里画，所以页面出现的那一刻再画一次
const view = shallowRef(draw())
onMounted(() => { view.value = draw() })

// 有制品的库：说明为什么不能删除
function onWhy(seq: number) {
  const repo = findRepo(seq)
  if (repo) explainRepoUndeletable(repo)
}
// 空库：输入名字确认后删除；点的时候库里已经有制品了，也只给说明
function onDel(seq: number) {
  const repo = findRepo(seq)
  if (!repo) return
  if (artifactsOf(repo).length) { explainRepoUndeletable(repo); return }
  confirmRepoDelete(repo, () => {
    // 已经删掉了（比如同一个确认被触发了两次）就什么也不做，绝不能按 -1 删掉别的库
    const i = REPOS.indexOf(repo)
    if (i < 0) return
    REPOS.splice(i, 1)
    delete ARTIFACTS[repo.seq]
    renderTree()
    // 对话框还开着时静态页整个重写了卡片和类型卡片：打开对话框前焦点所在的元素没了，关上后焦点回不到那里
    markRedrawnUnderModal('#rp-grid')
    markRedrawnUnderModal('#rp-types')
    view.value = draw()
    toast(`已删除制品库 ${esc(repo.name)}`)
  })
}
</script>

<template>
  <PageActions>
    <a class="btn primary" href="#/repositories/new">
      <Icon name="plus" />
      <span class="lbl-t">新建制品库</span>
    </a>
  </PageActions>
  <header class="ph">
    <div class="ph-eyebrow">制品库</div>
    <h1 class="ph-title">制品库 <ApiTag m="GET" path="/api/artifacts/repositories" :svc="9998" /></h1>
    <p class="ph-lede">制品库把构建产物存进火山引擎 TOS。每个库只接受一种类型的文件，对象按 <span class="mono nowrap">bucket/库名/制品名</span> 存放。</p>
  </header>
  <div class="toolbar">
    <span class="t2" id="rp-count" style="font-size:13px">共 {{ view.count }} 个，按创建时间从新到旧</span>
    <span class="spacer"></span>
    <NoApiTag tip="列表接口没有搜索、筛选和排序参数，顺序固定为创建时间倒序" label="无搜索和排序" />
  </div>
  <div class="repo-grid" id="rp-grid">
    <template v-if="view.count">
      <RepoCard v-for="c in view.cards" :key="c.r.seq" v-bind="c" @why="onWhy" @del="onDel" />
    </template>
    <div v-else class="card empty" style="grid-column:1/-1">
      <div class="em-ico">
        <Icon name="repo" />
      </div>
      <h3>还没有制品库</h3>
      <p>先建一个制品库，再把构建产物传上来。</p>
      <div class="row">
        <a class="btn primary" href="#/repositories/new"><Icon name="plus" />新建制品库</a>
      </div>
    </div>
  </div>
  <p class="help" style="margin-top:18px">制品不能删除，所以只有从来没有上传过的空库才能删除；删除只去掉索引，不会动 bucket 里的对象。</p>
  <section class="sec">
    <div class="sec-head">
      <h2 class="sec-title">三种类型分别接受什么 <NoApiTag tip="没有接口说明各类型的规则；这些规则按 ArtifactNaming 写死在页面上" /></h2>
      <span class="sec-sub">类型在新建时选定，之后不能修改。制品名由文件名和版本推导：上传名-版本[.扩展名]。</span>
    </div>
    <div class="rx-types" id="rp-types">
      <TypeRuleCard v-for="x in view.types" :key="x.t" v-bind="x" />
    </div>
    <p class="help" style="margin-top:12px">三种类型都先检查版本和文件名：只能用字母、数字、点、下划线和短横线，以字母或数字开头，不能有连续两个点（<code>..</code>）；版本里提到 snapshot 就必须以大写的 <span class="nobr">-SNAPSHOT</span> 结尾。不合规则是 ARTIFACT_NAME_INVALID，扩展名不对是 ARTIFACT_FILE_TYPE_NOT_ALLOWED，这两类检查都在读请求体之前返回；GOLANG 的 ELF 检查要先读文件的前 4 个字节，同样在写入 TOS 之前拒绝。</p>
  </section>
</template>
