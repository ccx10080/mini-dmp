<template>
  <div class="assets-catalog-shell">
    <a-tabs v-model:active-key="catalogTab" type="rounded" size="medium" class="catalog-main-tabs">
      <a-tab-pane key="unified" title="全域统一资产目录">
        <UnifiedCatalogTab
          ref="unifiedTabRef"
          :zombie-count="zombieCount"
          @open-table="handleOpenTable"
          @switch-tab="handleSwitchTab"
          @catalog-loaded="handleCatalogLoaded"
          @favorite-toggled="handleFavoriteToggled"
          @refresh-all="refreshCrossTabs"
          @trace-lineage="(nodeId) => emit('trace-lineage', nodeId)"
          @navigate="(menu) => emit('navigate', menu)"
        />
      </a-tab-pane>

      <a-tab-pane key="tables" title="物理表元数据">
        <PhysicalTableTab
          ref="physicalTabRef"
          :favorited-urns="favoritedUrns"
          :gov-score-map="govScoreMap"
          @favorite-toggled="handleFavoriteToggled"
          @refresh-all="refreshCrossTabs"
          @trace-lineage="(nodeId) => emit('trace-lineage', nodeId)"
          @navigate="(menu) => emit('navigate', menu)"
        />
      </a-tab-pane>

      <a-tab-pane
        key="cockpit"
        :title="`治理健康度${zombieCount ? ` (${zombieCount}待清理)` : ''}`"
      >
        <GovernanceCockpitTab
          ref="cockpitTabRef"
          :is-active="catalogTab === 'cockpit'"
          @open-asset="handleOpenAssetFromCockpit"
          @overview-loaded="handleCockpitOverviewLoaded"
          @refresh-all="refreshCrossTabs"
        />
      </a-tab-pane>
    </a-tabs>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import UnifiedCatalogTab from '../components/assets/UnifiedCatalogTab.vue';
import PhysicalTableTab from '../components/assets/PhysicalTableTab.vue';
import GovernanceCockpitTab from '../components/assets/GovernanceCockpitTab.vue';

const emit = defineEmits<{
  (e: 'trace-lineage', nodeId: string): void;
  (e: 'navigate', menu: string): void;
}>();

const catalogTab = ref<'unified' | 'tables' | 'cockpit'>('unified');
const unifiedTabRef = ref<InstanceType<typeof UnifiedCatalogTab> | null>(null);
const physicalTabRef = ref<InstanceType<typeof PhysicalTableTab> | null>(null);
const cockpitTabRef = ref<InstanceType<typeof GovernanceCockpitTab> | null>(null);

const favoritedUrns = ref<string[]>([]);
const govScoreMap = ref<Record<string, number>>({});
const zombieCount = ref(0);

function handleSwitchTab(tab: 'unified' | 'tables' | 'glossary' | 'requests' | 'cockpit') {
  if (tab === 'glossary') {
    emit('navigate', 'glossary');
    return;
  }
  if (tab === 'requests') {
    emit('navigate', 'security:grants');
    return;
  }
  catalogTab.value = tab;
  if (tab === 'cockpit') {
    cockpitTabRef.value?.loadGovernanceCockpit();
  }
}

function handleCatalogLoaded(payload: { items: any[]; pendingRequests: number; favoritedUrns?: string[] }) {
  if (payload.favoritedUrns) {
    favoritedUrns.value = payload.favoritedUrns;
  }
}

function handleFavoriteToggled(payload: { urn: string; favorited: boolean }) {
  const next = new Set(favoritedUrns.value);
  if (payload.favorited) next.add(payload.urn);
  else next.delete(payload.urn);
  favoritedUrns.value = Array.from(next);
}

function handleCockpitOverviewLoaded(payload: { zombieCount: number; govScoreMap: Record<string, number> }) {
  zombieCount.value = payload.zombieCount;
  govScoreMap.value = payload.govScoreMap;
}

function handleOpenTable(tableId: number) {
  physicalTabRef.value?.openTableById(tableId);
}

function handleOpenAssetFromCockpit(item: any) {
  unifiedTabRef.value?.openUnifiedAsset(item);
}

async function refreshCrossTabs() {
  await Promise.all([
    unifiedTabRef.value?.loadUnifiedCatalog(),
    cockpitTabRef.value?.loadGovernanceCockpit(),
  ]);
}
</script>

<style scoped>
.catalog-main-tabs :deep(.arco-tabs-content) {
  padding-top: 12px;
}

/* 跨子组件共享基础样式 */
.assets-catalog-shell :deep(.star-btn) {
  border: none;
  background: transparent;
  cursor: pointer;
  font-size: 16px;
  color: var(--dmp-text-secondary);
  opacity: 0.55;
  padding: 0;
}
.assets-catalog-shell :deep(.star-btn.on) {
  color: #ffb400;
  opacity: 1;
}
.assets-catalog-shell :deep(.gov-score-cell) {
  display: flex;
  align-items: center;
  gap: 6px;
}
.assets-catalog-shell :deep(.gov-bar-track) {
  flex: 1;
  height: 7px;
  border-radius: 999px;
  background: var(--dmp-surface-subtle);
  overflow: hidden;
}
.assets-catalog-shell :deep(.gov-bar-fill) {
  height: 100%;
  border-radius: 999px;
}
.assets-catalog-shell :deep(.gov-score-txt) {
  font-size: 11.5px;
  font-weight: 600;
  width: 34px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}
.assets-catalog-shell :deep(.table-link-row) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
}
.assets-catalog-shell :deep(.table-link) {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
  font-weight: 600;
  color: #165dff;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.assets-catalog-shell :deep(.table-link:hover) {
  text-decoration: underline;
}
.assets-catalog-shell :deep(.detail-header-strip) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  margin-bottom: 14px;
}
.assets-catalog-shell :deep(.unified-facet-bar) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.assets-catalog-shell :deep(.unified-asset-sub) {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
.assets-catalog-shell :deep(.unified-urn) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.assets-catalog-shell :deep(.relation-card) {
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
.assets-catalog-shell :deep(.hot-assets-title) {
  font-size: 12.5px;
  font-weight: 700;
  white-space: nowrap;
}
</style>
