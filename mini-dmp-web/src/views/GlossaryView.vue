<template>
  <div class="glossary-page-shell">
    <GlossaryTab :unified-items="unifiedItems" @refresh-all="loadUnifiedItems" />
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { dmpApi } from '../api/client';
import GlossaryTab from '../components/assets/GlossaryTab.vue';

const unifiedItems = ref<any[]>([]);

async function loadUnifiedItems() {
  try {
    const res = await dmpApi.searchUnifiedCatalog({});
    unifiedItems.value = res?.items || [];
  } catch {
    // ignore
  }
}

onMounted(loadUnifiedItems);
</script>

<style scoped>
.glossary-page-shell :deep(.unified-facet-bar) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.glossary-page-shell :deep(.unified-asset-sub) {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
.glossary-page-shell :deep(.unified-urn) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.glossary-page-shell :deep(.detail-header-strip) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
}
.glossary-page-shell :deep(.relation-card) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 9px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 8px;
}
</style>
