<script setup lang="ts">
// 上传完成的结果卡片（静态页的 doneHtml()，上传完成后 draw() 画在 #up-main 里）：服务端返回的字段，
// 以及查看制品、用能选到这个制品的流水线部署（打开页面时读到的流水线列表里的第一条；没读到列表时说流水线服务没有响应）、再传一个
import BytesText from '../../components/BytesText.vue'
import CopyLine from '../../components/CopyLine.vue'
import FileName from '../../components/FileName.vue'
import Icon from '../../components/Icon.vue'
import { fmtSize, fmtTime } from '../../lib/format'
import { useUploadCtl, type DoneView } from './controller'

defineProps<{ v: DoneView }>()
const up = useUploadCtl()
</script>

<template>
  <div class="card pad done-card">
    <div class="done-head">
      <span class="done-ico">
        <Icon name="check" />
      </span>
      <div>
        <h2 class="card-title">上传完成</h2>
        <p class="card-sub">{{ v.x.overwritten ? '200 OK · 覆盖了原来的 SNAPSHOT' : '201 Created · 新制品' }} · 服务端算出的大小和 SHA-256 如下</p>
      </div>
    </div>
    <div class="big-name" style="margin-top:16px">
      <FileName :name="v.x.artifactName" :upload-name="v.x.uploadName" />
    </div>
    <dl class="dl" style="margin-top:12px">
      <div>
        <dt>上传名<code>uploadName</code></dt>
        <dd class="mono">{{ v.x.uploadName }}</dd>
      </div>
      <div>
        <dt>版本<code>version</code></dt>
        <dd class="mono">{{ v.x.version }}</dd>
      </div>
      <div>
        <dt>SNAPSHOT<code>snapshot</code></dt>
        <dd class="mono">{{ v.x.snapshot }}</dd>
      </div>
      <div>
        <dt>已覆盖<code>overwritten</code></dt>
        <dd class="mono">{{ v.x.overwritten }}</dd>
      </div>
      <div>
        <dt>大小<code>sizeBytes</code></dt>
        <dd>{{ fmtSize(v.x.sizeBytes) }} <span class="t2">· <BytesText :n="v.x.sizeBytes" /></span></dd>
      </div>
      <div>
        <dt>上传时间<code>uploadedAt</code></dt>
        <dd>{{ fmtTime(v.x.uploadedAt, true) }}</dd>
      </div>
      <div class="full">
        <dt>SHA-256<code>sha256</code></dt>
        <dd>
          <CopyLine :text="v.x.sha256" />
          <span v-if="v.x.checked" class="ok-t"><Icon name="check" />和 X-Firefly-Sha256 一致</span>
        </dd>
      </div>
    </dl>
    <div class="row" style="margin-top:20px">
      <a class="btn primary" :href="`#/repositories/${encodeURIComponent(v.repoId)}/artifacts/${encodeURIComponent(v.x.artifactName)}`">查看制品</a>
      <a
        v-if="v.pipe"
        class="btn"
        :href="`#/pipelines/trigger?pipeline=${v.pipe.id}&artifact=${encodeURIComponent(v.x.artifactName)}`"
      ><Icon name="play" />用 {{ v.pipe.name }} 部署</a>
      <span v-else-if="v.pipesDown" class="dim">流水线服务没有响应</span>
      <button type="button" class="btn ghost" data-act="again" @click="up.again()">再传一个</button>
    </div>
  </div>
</template>
