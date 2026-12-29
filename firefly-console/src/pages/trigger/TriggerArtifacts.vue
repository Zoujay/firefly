<script setup lang="ts">
// 选择这次要部署的制品（静态页的 artStep，放在 #tgx-art-b 里）。v 是页面重画时算好的值（选中、筛选、翻页时才换），
// 输入、选中、翻页都交给页面处理。可选的制品读不到（不是制品库已删除）时只显示原因
import FileName from '../../components/FileName.vue'
import Icon from '../../components/Icon.vue'
import NoApiTag from '../../components/NoApiTag.vue'
import Pager from '../../components/Pager.vue'
import RelBadge from '../../components/RelBadge.vue'
import TypeBadge from '../../components/TypeBadge.vue'
import TriggerLinkWarn from './TriggerLinkWarn.vue'
import type { ArtView } from './view'

defineProps<{ v: ArtView }>()
const emit = defineEmits<{ search: [e: Event]; pick: [e: Event]; page: [n: number] }>()
</script>

<template>
  <template v-if="v.kind === 'input'">
    <TriggerLinkWarn v-if="v.warn" :e="v.warn" />
    <div class="callout">
      <Icon name="info" />
      <div v-if="v.github" class="co-d">GitHub 流水线手动触发时不需要选择制品，请求里也不带 <code>triggerInput</code>。这样启动的执行没有分支和提交信息。</div>
      <div v-else class="co-d">旧版 Volcano 来源手动触发时不需要任何输入，请求里不带 <code>triggerInput</code>。</div>
    </div>
  </template>
  <div v-else-if="v.kind === 'gone'" class="callout bad">
    <Icon name="alert" />
    <div>
      <div class="co-t">这条流水线的制品库已经不存在了</div>
      <div class="co-d">接口会返回 <code>ARTIFACT_REPOSITORY_NOT_FOUND</code>，这条流水线不能再触发。流水线不能修改，请新建一条指向现有制品库的流水线。</div>
    </div>
  </div>
  <div v-else-if="v.kind === 'error'" class="callout bad">
    <Icon name="alert" />
    <div>
      <div class="co-t">现在读不到可选的制品</div>
      <div class="co-d">{{ v.text }}</div>
    </div>
  </div>
  <div v-else-if="v.kind === 'none'" class="card empty" style="padding:36px 20px">
    <div class="em-ico">
      <Icon name="box" />
    </div>
    <h3>还没有可以选的制品</h3>
    <p v-if="v.uploadName"><span class="mono">{{ v.repoName }}</span> 里还没有上传名为 <span class="mono">{{ v.uploadName }}</span> 的制品。先传一个上来，再回到这里触发。</p>
    <p v-else><span class="mono">{{ v.repoName }}</span> 里还没有制品。先传一个上来，再回到这里触发。</p>
    <div class="row">
      <a class="btn primary" :href="`#/upload?repository=${v.repoId}`"><Icon name="upload" />上传制品</a>
    </div>
  </div>
  <template v-else>
    <TriggerLinkWarn v-if="v.warn" :e="v.warn" />
    <div v-if="v.from" class="callout info tgx-from">
      <Icon name="info" />
      <div class="co-d">已预选 <b class="mono">{{ v.artifact }}</b>{{ `，来自${v.from}。要换一个，直接在下面重新选。` }}</div>
    </div>
    <p v-if="v.uploadName" class="help" style="margin:0 0 14px">只能从 <b class="mono">{{ v.repoName }}</b> <TypeBadge :t="v.repoType" /> 里上传名为 <code>{{ v.uploadName }}</code>{{ ` 的最近 ${v.limit} 个制品里选。按上传时间从新到旧排列，SNAPSHOT 也可以选。` }}</p>
    <p v-else class="help" style="margin:0 0 14px">只能从 <b class="mono">{{ v.repoName }}</b> <TypeBadge :t="v.repoType" />{{ ` 最近上传的 ${v.limit} 个制品里选。按上传时间从新到旧排列，SNAPSHOT 也可以选。` }}</p>
    <div class="toolbar" style="margin-bottom:12px">
      <label class="inp-wrap">
        <Icon name="search" />
        <input
          class="inp"
          id="tp-q"
          type="search"
          placeholder="按名称或版本筛选（本地）"
          aria-label="筛选制品（在取回的可选制品里本地筛选）"
          :value="v.text"
          autocomplete="off"
          @input="emit('search', $event)"
        >
      </label>
      <NoApiTag tip="选择接口只有 page 和 size，这里在取回的最多 100 个里本地筛选" label="筛选无接口" />
      <span class="count">共 {{ v.total }} 个可选 · 每页 {{ v.size }} 个</span>
    </div>
    <div v-if="v.rows.length" class="list" role="radiogroup" aria-label="选择一个制品">
      <label
        v-for="r in v.rows"
        :key="r.name"
        :class="['li ap-row', { on: r.name === v.artifact }]"
        :data-kbd-row="'art-' + r.name"
      >
        <input
          type="radio"
          name="tp-art"
          :value="r.name"
          :checked="r.name === v.artifact"
          data-kbd-open
          @change="emit('pick', $event)"
        >
        <span class="radio-dot" aria-hidden="true"></span>
        <div style="min-width:0">
          <div class="li-title">
            <span class="art">
              <FileName :name="r.name" :upload-name="r.uploadName" />
            </span>
            <RelBadge :a="r" />
          </div>
          <div class="li-line">版本 <span class="mono">{{ r.version }}</span> · 上传名 <span class="mono">{{ r.uploadName }}</span></div>
        </div>
        <span class="ap-size num">{{ r.size }}</span>
        <span class="ap-sha id" :title="`sha256 ${r.sha}`">{{ r.short }}</span>
        <span class="ap-time">
          <span>{{ r.day }}</span>
          <span class="t2">{{ r.ago }}</span>
        </span>
      </label>
    </div>
    <div v-else class="card empty" style="padding:36px 20px">
      <div class="em-ico">
        <Icon name="search" />
      </div>
      <h3>没有匹配的制品</h3>
      <p>换个关键词试试。</p>
    </div>
    <Pager
      v-if="v.pages > 1"
      :page="v.page"
      :pages="v.pages"
      :total="v.count"
      :size="v.size"
      @go="(n) => emit('page', n)"
    />
    <div v-if="v.snapChosen" class="callout warn" style="margin-top:14px">
      <Icon name="alert" />
      <div>
        <div class="co-t">你选的是 SNAPSHOT</div>
        <div class="co-d">触发时会冻结它此刻的 SHA-256。如果部署前有人重新上传了同名 SNAPSHOT，部署会以 <code>ARTIFACT_OVERWRITTEN</code> 失败，重试也没有用，只能重新触发。</div>
      </div>
    </div>
  </template>
</template>
