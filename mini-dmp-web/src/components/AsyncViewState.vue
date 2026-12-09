<template>
  <div class="async-view-state">
    <a-card v-if="mode === 'loading'" :bordered="false" class="async-view-card">
      <a-skeleton animation>
        <a-space direction="vertical" :style="{ width: '100%' }" size="large">
          <a-skeleton-line :rows="4" :widths="['40%', '100%', '88%', '72%']" />
          <a-skeleton-line :rows="3" :widths="['100%', '92%', '64%']" />
        </a-space>
      </a-skeleton>
    </a-card>
    <a-result
      v-else
      status="error"
      title="模块加载失败"
      :subtitle="message || '页面分片加载超时或版本已更新，请刷新重试'"
      class="async-view-result"
    >
      <template #extra>
        <a-space>
          <a-button type="primary" @click="reloadPage">刷新页面</a-button>
        </a-space>
      </template>
    </a-result>
  </div>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    mode?: 'loading' | 'error';
    message?: string;
  }>(),
  {
    mode: 'loading',
    message: '',
  }
);

function reloadPage() {
  window.location.reload();
}
</script>

<style scoped>
.async-view-state {
  padding: 24px 0;
}
.async-view-card {
  border-radius: 10px;
}
.async-view-result {
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  padding: 40px 24px;
}
</style>
