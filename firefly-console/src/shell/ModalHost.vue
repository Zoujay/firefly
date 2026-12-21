<script setup lang="ts">
// 全页唯一的对话框（dialog#modal），内容由 openModal() 决定
import { onBeforeUnmount, onMounted, ref } from 'vue'
import Icon from '../components/Icon.vue'
import { modal, modalBody, modalBodyProps, onModalCancel, onModalClick, onModalClose, registerModalDialog } from '../services/modal'

const dlg = ref<HTMLDialogElement | null>(null)
onMounted(() => registerModalDialog(dlg.value))
onBeforeUnmount(() => registerModalDialog(null))
</script>

<template>
  <dialog
    ref="dlg"
    :class="['modal', { 'm-long': modal.long }]"
    id="modal"
    aria-labelledby="modal-title"
    :style="{ width: modal.wide ? 'min(640px, calc(100vw - 32px))' : '' }"
    :data-busy="modal.busy ? '1' : undefined"
    @click="onModalClick"
    @cancel="onModalCancel"
    @close="onModalClose"
  >
    <template v-if="modal.seq">
      <div class="m-head">
        <h2 class="m-title" id="modal-title" v-html="modal.title"></h2>
        <button type="button" class="btn icon ghost sm" data-m="close" aria-label="关闭">
          <Icon name="x" />
        </button>
      </div>
      <div v-if="typeof modalBody === 'string'" :key="'s' + modal.seq" class="m-body" v-html="modalBody"></div>
      <div v-else :key="'c' + modal.seq" class="m-body">
        <component :is="modalBody" v-bind="modalBodyProps" />
      </div>
      <div class="m-foot">
        <button v-if="modal.cancel" type="button" class="btn" data-m="close">{{ modal.cancel }}</button>
        <button
          v-if="modal.confirm"
          type="button"
          :class="['btn', modal.danger ? 'danger solid' : 'primary', { busy: modal.busy }]"
          data-m="ok"
          :disabled="modal.busy || modal.okDisabled"
        ><span v-if="modal.busy" class="spin"></span>{{ modal.confirm }}</button>
      </div>
    </template>
  </dialog>
</template>
