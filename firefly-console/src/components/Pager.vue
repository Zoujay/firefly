<script setup lang="ts">
// 分页条（静态页“执行记录”一节的 pager）：total 为 0 时什么也不显示。点页码或前后按钮时发出 go(页码)，页面自己决定怎么翻页、要不要滚动
import { computed } from 'vue'
import Icon from './Icon.vue'

const props = defineProps<{ page: number; pages: number; total: number; size: number }>()
const emit = defineEmits<{ go: [page: number] }>()
const from = computed(() => (props.page - 1) * props.size + 1)
const to = computed(() => Math.min(props.total, props.page * props.size))
</script>

<template>
  <nav v-if="total" class="pager" aria-label="分页">
    <span>第 {{ from }}–{{ to }} 条，共 {{ total }} 条</span>
    <div class="pages">
      <button
        type="button"
        class="pg"
        :data-page="page - 1"
        aria-label="上一页"
        :disabled="page <= 1"
        @click="emit('go', page - 1)"
      >
        <Icon name="chevL" />
      </button>
      <button
        v-for="i in pages"
        :key="i"
        type="button"
        class="pg"
        :data-page="i"
        :aria-current="i === page ? 'page' : undefined"
        @click="emit('go', i)"
      >{{ i }}</button>
      <button
        type="button"
        class="pg"
        :data-page="page + 1"
        aria-label="下一页"
        :disabled="page >= pages"
        @click="emit('go', page + 1)"
      >
        <Icon name="chevR" />
      </button>
    </div>
  </nav>
</template>
