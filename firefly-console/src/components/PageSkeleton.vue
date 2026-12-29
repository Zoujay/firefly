<script setup lang="ts">
// 切换页面时先显示 160 毫秒的骨架（静态页的 skeleton）
</script>

<template>
  <div class="sk-wrap" aria-hidden="true">
    <div class="sk" style="width:110px;height:13px"></div>
    <div class="sk" style="width:42%;height:30px;margin-top:12px"></div>
    <div class="sk" style="width:62%;height:14px;margin-top:16px"></div>
    <div class="sk" style="height:132px;margin-top:34px;border-radius:14px"></div>
    <div class="sk" style="height:240px;margin-top:16px;border-radius:14px"></div>
  </div>
</template>
