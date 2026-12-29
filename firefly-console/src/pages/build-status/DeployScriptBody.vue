<script setup lang="ts">
// 部署脚本对话框的正文（静态页 openDeployScript 里的 body）：部署参数、脚本（查看器的按钮在对话框里照样能用）和执行方式。
// 参数和脚本来自流水线详情（GET /api/pipelines/{pipelineId} 的 pluginRaw）
import ApiTag from '../../components/ApiTag.vue'
import Icon from '../../components/Icon.vue'
import LogViewer from './LogViewer.vue'

defineProps<{ instanceId: string; appName: string; runAs: string; timeoutSeconds: number; script: string; lines: number; bytes: number }>()
</script>

<template>
  <div class="dep-meta">
    <span class="pill"><Icon name="server" />instanceId <span class="mono">{{ instanceId }}</span></span>
    <span class="pill">appName <span class="mono">{{ appName }}</span></span>
    <span class="pill">runAs <span class="mono">{{ runAs }}</span></span>
    <span class="pill">timeoutSeconds <span class="mono">{{ timeoutSeconds }}</span></span>
  </div>
  <LogViewer
    :text="script"
    title="deployScript"
    icon="code"
    :meta="`${lines} 行 · ${bytes} / 2048 字节`"
    plain
    :fold="false"
    cls="lgv-scr"
    label="部署脚本"
  />
  <p class="help" style="margin-top:12px">以 <code>{{ runAs }}</code> 身份用 /bin/bash 执行，工作目录是这次的发布目录 <code>/opt/firefly/{{ appName }}/releases/&lt;releaseId&gt;</code>，可以用 FIREFLY_ARTIFACT_FILE、FIREFLY_ARTIFACT_NAME、FIREFLY_ARTIFACT_VERSION 等环境变量。脚本以明文保存，GET /api/pipelines/{pipelineId} 和 GET /pipeline 都会原样返回，不要在里面写密钥。<ApiTag m="GET" path="/api/pipelines/{pipelineId}" :svc="9999" note="pluginRaw.deployScript 明文返回" /></p>
</template>
