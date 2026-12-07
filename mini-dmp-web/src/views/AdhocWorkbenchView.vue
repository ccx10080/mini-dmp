<template>
  <div class="workbench-tabs-shell">
    <!-- 多标签工作簿栏 -->
    <div class="wb-tab-bar">
      <div class="wb-tabs-scroll">
        <div
          v-for="tab in tabs"
          :key="tab.id"
          class="wb-tab-item"
          :class="{ active: activeTabId === tab.id }"
          @click="activeTabId = tab.id"
          @dblclick="startRename(tab)"
        >
          <span class="wb-tab-badge" :class="tab.mode === 'sql' ? 'sql' : 'olap'">
            {{ tab.mode === 'sql' ? 'SQL' : 'OLAP' }}
          </span>
          <a-input
            v-if="editingTabId === tab.id"
            v-model="editingTitle"
            size="mini"
            style="width: 118px"
            @blur="commitRename(tab)"
            @press-enter="commitRename(tab)"
            @click.stop
          />
          <span v-else class="wb-tab-title" :title="`${tab.title}（双击可重命名）`">{{ tab.title }}</span>
          <button
            v-if="tabs.length > 1"
            type="button"
            class="wb-tab-close"
            title="关闭标签页"
            @click.stop="closeTab(tab.id)"
          >×</button>
        </div>

        <button type="button" class="wb-add-btn" title="新建独立分析标签页" @click="addTab()">
          + 新建
        </button>
      </div>

      <span class="wb-tab-hint">{{ tabs.length }}/{{ MAX_TABS }}</span>
    </div>

    <!-- 独立多实例分析画布（v-show 保持切换零重载、状态完全隔离） -->
    <div v-for="tab in tabs" :key="tab.id" v-show="activeTabId === tab.id">
      <AdhocAnalysisView
        :initial-app="tab.initialApp"
        :allow-hash-restore="tab.allowHashRestore"
        @navigate="emit('navigate', $event)"
        @mode-change="tab.mode = $event"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import AdhocAnalysisView from './AdhocAnalysisView.vue';
import type { SavedDataApp } from '../utils/dataAppsStore';

interface AnalysisTab {
  id: string;
  title: string;
  mode: 'olap' | 'sql';
  initialApp?: SavedDataApp | null;
  allowHashRestore?: boolean;
}

const MAX_TABS = 8;

const props = defineProps<{ initialApp?: SavedDataApp | null }>();
const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

let tabSeq = 1;
const tabs = ref<AnalysisTab[]>([
  {
    id: `tab_${Date.now()}_${tabSeq}`,
    title: props.initialApp?.name || '分析页 1',
    mode: 'olap',
    initialApp: props.initialApp || null,
    allowHashRestore: true,
  },
]);
const activeTabId = ref(tabs.value[0].id);

const editingTabId = ref('');
const editingTitle = ref('');

function addTab(app?: SavedDataApp | null) {
  if (tabs.value.length >= MAX_TABS) {
    Message.warning(`最多同时打开 ${MAX_TABS} 个分析标签页`);
    return;
  }
  tabSeq += 1;
  const newTab: AnalysisTab = {
    id: `tab_${Date.now()}_${tabSeq}`,
    title: app?.name || `分析页 ${tabSeq}`,
    mode: 'olap',
    initialApp: app || null,
    allowHashRestore: false,
  };
  tabs.value.push(newTab);
  activeTabId.value = newTab.id;
}

function closeTab(id: string) {
  if (tabs.value.length <= 1) return;
  const idx = tabs.value.findIndex((t) => t.id === id);
  if (idx < 0) return;
  tabs.value.splice(idx, 1);
  if (activeTabId.value === id) {
    activeTabId.value = tabs.value[Math.max(0, idx - 1)].id;
  }
}

function startRename(tab: AnalysisTab) {
  editingTabId.value = tab.id;
  editingTitle.value = tab.title;
}

function commitRename(tab: AnalysisTab) {
  const val = editingTitle.value.trim();
  if (val) tab.title = val;
  editingTabId.value = '';
}

watch(
  () => props.initialApp,
  (app) => {
    if (!app) return;
    const existing = tabs.value.find((t) => t.initialApp?.id === app.id);
    if (existing) {
      activeTabId.value = existing.id;
      return;
    }
    addTab(app);
  }
);
</script>

<style scoped>
.wb-tab-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
  padding: 4px 8px;
  border-radius: 8px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
}
.wb-tabs-scroll {
  display: flex;
  align-items: center;
  gap: 6px;
  overflow-x: auto;
  flex: 1;
}
.wb-tab-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 7px;
  border: 1px solid transparent;
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.14s ease;
}
.wb-tab-item:hover {
  border-color: var(--dmp-border);
  color: var(--dmp-text);
}
.wb-tab-item.active {
  background: rgba(22, 93, 255, 0.1);
  border-color: rgba(22, 93, 255, 0.45);
  color: #165dff;
  font-weight: 600;
}
.wb-tab-badge {
  font-size: 10px;
  font-weight: 700;
  padding: 1px 5px;
  border-radius: 4px;
}
.wb-tab-badge.olap {
  background: rgba(22, 93, 255, 0.14);
  color: #165dff;
}
.wb-tab-badge.sql {
  background: rgba(114, 46, 209, 0.14);
  color: #722ed1;
}
.wb-tab-title {
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.wb-tab-close {
  border: none;
  background: transparent;
  color: inherit;
  opacity: 0.55;
  cursor: pointer;
  padding: 0 2px;
  font-size: 14px;
  line-height: 1;
}
.wb-tab-close:hover {
  opacity: 1;
  color: #f53f3f;
}
.wb-add-btn {
  border: 1px dashed var(--dmp-border);
  background: transparent;
  color: var(--dmp-text-secondary);
  font-size: 12px;
  padding: 5px 10px;
  border-radius: 7px;
  cursor: pointer;
  white-space: nowrap;
}
.wb-add-btn:hover {
  border-color: #165dff;
  color: #165dff;
}
.wb-tab-hint {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  opacity: 0.7;
  white-space: nowrap;
}
</style>
