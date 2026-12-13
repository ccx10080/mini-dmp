<template>
  <!-- 独立 H5 / 分享页精简壳（免侧边栏与后台顶栏，适合手机微信/钉钉/飞书打开或 iframe 嵌入） -->
  <div v-if="standaloneDashboardCode" class="dmp-standalone-shell">
    <AsyncViewState v-if="viewError" mode="error" :message="viewError" />
    <DashboardWorkspaceView
      v-else
      :standalone="true"
      :share-code="standaloneDashboardCode"
      :embed="isEmbedShareMode"
      @exit-standalone="exitStandaloneShare"
    />
  </div>

  <a-layout v-else class="dmp-shell">
    <a-layout-sider
      collapsible
      :collapsed="collapsed"
      :width="224"
      :theme="siderTheme"
      class="dmp-sider"
      @collapse="collapsed = $event"
    >
      <div class="dmp-brand" @click="setMenu('overview')">
        <MiniDmpLogo :size="30" />
        <div v-if="!collapsed" class="dmp-brand-meta">
          <div class="dmp-brand-text">mini-dmp</div>
          <div class="dmp-brand-sub">Data Platform</div>
        </div>
      </div>

      <div class="dmp-nav-wrap">
        <a-menu
          v-model:open-keys="openSubMenus"
          :selected-keys="[activeMenu]"
          :theme="siderTheme"
          accordion
          class="dmp-menu"
          @menu-item-click="setMenu($event)"
        >
          <a-menu-item key="overview">
            <template #icon><icon-dashboard /></template>
            平台总览
          </a-menu-item>

          <a-sub-menu key="sub-dev">
            <template #icon><icon-code-block /></template>
            <template #title>数据研发</template>
            <a-menu-item key="datasources">
              <template #icon><icon-storage /></template>
              数据源管理
            </a-menu-item>
            <a-menu-item key="integration">
              <template #icon><icon-swap /></template>
              数据集成
            </a-menu-item>
            <a-menu-item key="modeling">
              <template #icon><icon-apps /></template>
              数仓建模
            </a-menu-item>
            <a-menu-item key="workbench">
              <template #icon><icon-branch /></template>
              开发与编排
            </a-menu-item>
          </a-sub-menu>

          <a-sub-menu key="sub-gov">
            <template #icon><icon-safe /></template>
            <template #title>数据治理</template>
            <a-menu-item key="assets">
              <template #icon><icon-layers /></template>
              资产目录
            </a-menu-item>
            <a-menu-item key="glossary">
              <template #icon><icon-book /></template>
              业务术语
            </a-menu-item>
            <a-menu-item key="lineage">
              <template #icon><icon-share-internal /></template>
              数据血缘
            </a-menu-item>
            <a-menu-item key="quality">
              <template #icon><icon-check-circle /></template>
              数据质量
            </a-menu-item>
            <a-menu-item key="security">
              <template #icon><icon-lock /></template>
              数据安全
            </a-menu-item>
          </a-sub-menu>

          <a-sub-menu key="sub-semantic">
            <template #icon><icon-relation /></template>
            <template #title>语义与指标</template>
            <a-menu-item key="models">
              <template #icon><icon-mind-mapping /></template>
              语义模型
            </a-menu-item>
            <a-menu-item key="metrics">
              <template #icon><icon-bar-chart /></template>
              指标管理
            </a-menu-item>
          </a-sub-menu>

          <a-sub-menu key="sub-consume">
            <template #icon><icon-apps /></template>
            <template #title>数据应用</template>
            <a-menu-item key="adhoc">
              <template #icon><icon-search /></template>
              自助分析
            </a-menu-item>
            <a-menu-item key="reports">
              <template #icon><icon-file /></template>
              电子表格
            </a-menu-item>
            <a-menu-item key="dashboards">
              <template #icon><icon-computer /></template>
              数据看板
            </a-menu-item>
            <a-menu-item key="data-service">
              <template #icon><icon-code /></template>
              数据服务
            </a-menu-item>
          </a-sub-menu>

          <a-sub-menu key="sub-ops">
            <template #icon><icon-schedule /></template>
            <template #title>运维中心</template>
            <a-menu-item key="scheduler">
              <template #icon><icon-calendar /></template>
              调度与补数
            </a-menu-item>
            <a-menu-item key="cluster">
              <template #icon><icon-desktop /></template>
              集群监控
            </a-menu-item>
          </a-sub-menu>
        </a-menu>
      </div>
    </a-layout-sider>

    <a-layout>
      <a-layout-header class="dmp-header">
        <div class="dmp-header-left">
          <span v-if="currentPageMeta.group" class="dmp-header-group">{{ currentPageMeta.group }}</span>
          <span v-if="currentPageMeta.group" class="dmp-header-sep">/</span>
          <span class="dmp-header-title">{{ currentPageMeta.title }}</span>
          <span class="dmp-header-desc">{{ currentPageMeta.desc }}</span>
        </div>
        <a-space size="small">
          <button type="button" class="dmp-cmd-trigger" @click="openQuickJump">
            <icon-search style="font-size: 13px; opacity: 0.65" />
            <span>快速跳转</span>
            <kbd class="dmp-kbd">⌘K</kbd>
          </button>
          <div class="dmp-env-pill" :class="`env-${activeEnv.toLowerCase()}`">
            <span class="dmp-env-dot" />
            <a-select v-model="activeEnv" size="mini" :bordered="false" style="width: 102px" @change="onSwitchEnv">
              <a-option value="DEV">DEV · 开发</a-option>
              <a-option value="TEST">TEST · 测试</a-option>
              <a-option value="PROD">PROD · 生产</a-option>
            </a-select>
            <a-button size="mini" type="text" @click="envDrawerVisible = true">发布</a-button>
          </div>
          <a-radio-group v-model="styleTheme" type="button" size="small" @change="applyTheme">
            <a-radio value="modern">极简</a-radio>
            <a-radio value="business">商务</a-radio>
          </a-radio-group>
          <a-tooltip :content="isDark ? '切换浅色模式' : '切换深色模式'">
            <a-button size="small" shape="circle" @click="toggleDark">
              <icon-moon-fill v-if="!isDark" />
              <icon-sun-fill v-else />
            </a-button>
          </a-tooltip>
        </a-space>
      </a-layout-header>

      <a-layout-content class="dmp-content" :class="{ 'is-wide-workspace': isWideWorkspace }">
        <div class="dmp-content-inner" :class="{ 'is-wide-workspace': isWideWorkspace }">
          <AsyncViewState v-if="viewError" mode="error" :message="viewError" />
          <template v-else>
            <OverviewPlaygroundView v-if="activeMenu === 'overview'" @navigate="setMenu" />
            <DatasourcesView v-else-if="activeMenu === 'datasources'" />
            <DataIntegrationView v-else-if="activeMenu === 'integration'" />
            <WarehouseModelingView
              v-else-if="activeMenu === 'modeling'"
              :initial-table="modelingTargetTable"
              @navigate="setMenu"
              @trace-lineage="openLineageForNode"
              @open-metrics="openMetricsForTarget"
            />
            <WorkbenchView v-else-if="activeMenu === 'workbench'" />
            <AdhocWorkbenchView v-else-if="activeMenu === 'adhoc'" :initial-app="adhocTargetApp" @navigate="setMenu" />
            <ChineseReportView v-else-if="activeMenu === 'reports'" />
            <DashboardWorkspaceView v-else-if="activeMenu === 'dashboards'" @navigate="setMenu" @open-adhoc="openAdhocWithApp" @open-api="openDataServiceForApp" />
            <DataServiceView v-else-if="activeMenu === 'data-service'" :initial-api-app-id="apiTargetAppId" @navigate="setMenu" />
            <AssetsView v-else-if="activeMenu === 'assets'" @trace-lineage="openLineageForNode" @navigate="setMenu" />
            <GlossaryView v-else-if="activeMenu === 'glossary'" />
            <SchedulerView v-else-if="activeMenu === 'scheduler'" default-tab="jobs" @navigate="setMenu" />
            <SchedulerView v-else-if="activeMenu === 'cluster'" default-tab="cluster" @navigate="setMenu" />
            <DataModelsView v-else-if="activeMenu === 'models'" @navigate="setMenu" />
            <MetricsView
              v-else-if="activeMenu === 'metrics'"
              :initial-target="metricsTarget"
              @navigate="setMenu"
              @open-modeling="openModelingForTable"
              @trace-lineage="openLineageForNode"
            />
            <LineageView
              v-else-if="activeMenu === 'lineage'"
              :initial-node="lineageTargetNode"
              @navigate="setMenu"
              @open-modeling="openModelingForTable"
              @open-metrics="openMetricsForTarget"
            />
            <QualityView v-else-if="activeMenu === 'quality'" />
            <SecurityView v-else-if="activeMenu === 'security'" :initial-tab="securityInitialTab" />
          </template>
        </div>
      </a-layout-content>
    </a-layout>
    <EnvironmentDrawer v-model:visible="envDrawerVisible" :current-env="activeEnv" @switch-env="onSwitchEnv" />

    <!-- 全局快速跳转面板（⌘K / Ctrl+K） -->
    <a-modal
      v-model:visible="quickJumpVisible"
      :footer="false"
      :closable="false"
      :width="520"
      modal-class="dmp-cmd-modal"
      :body-style="{ padding: '0' }"
    >
      <div class="dmp-cmd-box">
        <div class="dmp-cmd-input-row">
          <icon-search style="font-size: 15px; color: var(--dmp-text-muted)" />
          <input
            ref="quickJumpInputRef"
            v-model="quickJumpQuery"
            class="dmp-cmd-input"
            placeholder="输入模块名称或关键词快速跳转（↑↓ 选择，Enter 进入，Esc 关闭）..."
            @keydown.down.prevent="moveQuickJump(1)"
            @keydown.up.prevent="moveQuickJump(-1)"
            @keydown.enter.prevent="confirmQuickJump"
          />
          <kbd class="dmp-kbd">ESC</kbd>
        </div>
        <div class="dmp-cmd-list">
          <div
            v-for="(item, idx) in filteredQuickJumpItems"
            :key="item.key"
            class="dmp-cmd-item"
            :class="{ 'is-active': idx === quickJumpIndex, 'is-current': item.key === activeMenu }"
            @mouseenter="quickJumpIndex = idx"
            @click="selectQuickJump(item.key)"
          >
            <div class="dmp-cmd-item-main">
              <span class="dmp-cmd-item-title">{{ item.title }}</span>
              <span v-if="item.group" class="dmp-cmd-item-group">{{ item.group }}</span>
            </div>
            <div class="dmp-cmd-item-desc">{{ item.desc }}</div>
          </div>
          <div v-if="!filteredQuickJumpItems.length" class="dmp-cmd-empty">未找到匹配的功能模块</div>
        </div>
      </div>
    </a-modal>
  </a-layout>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, h, nextTick, onErrorCaptured, onMounted, onUnmounted, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import MiniDmpLogo from './components/MiniDmpLogo.vue';
import EnvironmentDrawer from './components/EnvironmentDrawer.vue';
import AsyncViewState from './components/AsyncViewState.vue';
import { getActiveEnv } from './api/client';
import type { SavedDataApp } from './utils/dataAppsStore';
import { useRecentVisits } from './composables/useRecentVisits';

const AsyncLoading = { render: () => h(AsyncViewState, { mode: 'loading' }) };
const AsyncError = { render: () => h(AsyncViewState, { mode: 'error' }) };

function lazyView(loader: () => Promise<any>) {
  return defineAsyncComponent({
    loader,
    loadingComponent: AsyncLoading,
    errorComponent: AsyncError,
    delay: 120,
    timeout: 15_000,
  });
}

const OverviewPlaygroundView = lazyView(() => import('./views/OverviewPlaygroundView.vue'));
const DatasourcesView = lazyView(() => import('./views/DatasourcesView.vue'));
const DataIntegrationView = lazyView(() => import('./views/DataIntegrationView.vue'));
const WarehouseModelingView = lazyView(() => import('./views/WarehouseModelingView.vue'));
const WorkbenchView = lazyView(() => import('./views/WorkbenchView.vue'));
const AdhocWorkbenchView = lazyView(() => import('./views/AdhocWorkbenchView.vue'));
const ChineseReportView = lazyView(() => import('./views/ChineseReportView.vue'));
const DashboardWorkspaceView = lazyView(() => import('./views/DashboardWorkspaceView.vue'));
const DataServiceView = lazyView(() => import('./views/DataServiceView.vue'));
const AssetsView = lazyView(() => import('./views/AssetsView.vue'));
const GlossaryView = lazyView(() => import('./views/GlossaryView.vue'));
const SchedulerView = lazyView(() => import('./views/SchedulerView.vue'));
const DataModelsView = lazyView(() => import('./views/DataModelsView.vue'));
const MetricsView = lazyView(() => import('./views/MetricsView.vue'));
const LineageView = lazyView(() => import('./views/LineageView.vue'));
const QualityView = lazyView(() => import('./views/QualityView.vue'));
const SecurityView = lazyView(() => import('./views/SecurityView.vue'));

const collapsed = ref(false);
const validMenus = [
  'overview',
  'datasources',
  'integration',
  'modeling',
  'workbench',
  'models',
  'metrics',
  'glossary',
  'assets',
  'lineage',
  'quality',
  'security',
  'adhoc',
  'reports',
  'dashboards',
  'data-service',
  'scheduler',
  'cluster',
];

const menuParentMap: Record<string, string> = {
  datasources: 'sub-dev',
  integration: 'sub-dev',
  modeling: 'sub-dev',
  workbench: 'sub-dev',
  assets: 'sub-gov',
  glossary: 'sub-gov',
  lineage: 'sub-gov',
  quality: 'sub-gov',
  security: 'sub-gov',
  models: 'sub-semantic',
  metrics: 'sub-semantic',
  adhoc: 'sub-consume',
  reports: 'sub-consume',
  dashboards: 'sub-consume',
  'data-service': 'sub-consume',
  scheduler: 'sub-ops',
  cluster: 'sub-ops',
};

function parseStandaloneDashboardShare(): { code: string; embed: boolean } {
  const rawHash = window.location.hash || '';
  const [rawPath, rawQuery = ''] = rawHash.replace(/^#\/?/, '').split('?');
  const path = rawPath.trim();
  const params = new URLSearchParams(rawQuery);
  const embed = params.get('embed') === '1' || params.get('embed') === 'true';
  if (path === 'share/dashboard' || path === 'dashboards') {
    const d = (params.get('d') || '').trim();
    if (d) return { code: d, embed };
  }
  if (path.startsWith('pub/')) {
    const code = path.slice(4).trim();
    if (code) return { code, embed };
  }
  return { code: '', embed: false };
}

function readHashMenu() {
  const h = window.location.hash.replace(/^#\/?/, '').replace(/\?.*$/, '').trim();
  if (h === 'governance') return 'lineage';
  if (h === 'data-apps') return 'dashboards';
  return validMenus.includes(h) ? h : 'overview';
}

const initialShare = parseStandaloneDashboardShare();
const standaloneDashboardCode = ref(initialShare.code);
const isEmbedShareMode = ref(initialShare.embed);
const activeMenu = ref(readHashMenu());
const openSubMenus = ref<string[]>(menuParentMap[activeMenu.value] ? [menuParentMap[activeMenu.value]] : ['sub-gov']);
const lineageTargetNode = ref('');
const modelingTargetTable = ref('');
const metricsTarget = ref('');
const securityInitialTab = ref('');
const adhocTargetApp = ref<SavedDataApp | null>(null);
const apiTargetAppId = ref('');
const styleTheme = ref<'modern' | 'business'>('modern');
const isDark = ref(false);
const activeEnv = ref<string>(getActiveEnv());
const envDrawerVisible = ref(false);
const viewError = ref<string | null>(null);
const { recentVisits, recordVisit } = useRecentVisits();

onErrorCaptured((err) => {
  viewError.value = err instanceof Error ? err.message : String(err || '页面渲染异常');
  return false;
});

function exitStandaloneShare() {
  standaloneDashboardCode.value = '';
  isEmbedShareMode.value = false;
  setMenu('dashboards');
}

function setMenu(rawMenu: string) {
  let target = rawMenu;
  if (rawMenu.includes(':')) {
    const [base, sub] = rawMenu.split(':');
    target = base;
    if (base === 'security' && sub) {
      securityInitialTab.value = sub;
    }
  }
  if (target === 'governance') target = 'quality';
  if (!validMenus.includes(target)) return;
  viewError.value = null;
  standaloneDashboardCode.value = '';
  isEmbedShareMode.value = false;
  activeMenu.value = target;
  recordVisit(target);
  if (menuParentMap[target]) {
    openSubMenus.value = [menuParentMap[target]];
  }
  if (window.location.hash !== `#/${target}`) {
    window.location.hash = `#/${target}`;
  }
}

function openLineageForNode(nodeId: string) {
  lineageTargetNode.value = nodeId;
  setMenu('lineage');
}

function openModelingForTable(tableCode: string) {
  modelingTargetTable.value = tableCode;
  setMenu('modeling');
}

function openMetricsForTarget(target: string) {
  metricsTarget.value = target;
  setMenu('metrics');
}

function openAdhocWithApp(app: SavedDataApp) {
  adhocTargetApp.value = { ...app };
  setMenu('adhoc');
}

function openDataServiceForApp(appId: string) {
  apiTargetAppId.value = appId;
  setMenu('data-service');
}

function onSwitchEnv(env: any) {
  const code = String(env || 'PROD');
  activeEnv.value = code;
  localStorage.setItem('mini-dmp-env', code);
  Message.info(`已切换至 ${code} 环境（ETL 运行将自动按该环境规则隔离 Schema 与变量）`);
}

const pageMetaMap: Record<string, { group: string; title: string; desc: string }> = {
  overview: { group: '', title: '平台总览', desc: '中台资产全景、查询性能监控与语义调用审计' },
  datasources: { group: '数据研发', title: '数据源管理', desc: '多引擎数据库连接纳管、探活与只读 SQL 调试' },
  integration: { group: '数据研发', title: '数据集成', desc: '离线批量入仓/共享同步、实时 CDC 与 Kafka 流处理' },
  modeling: { group: '数据研发', title: '数仓建模', desc: 'ODS/DIM/DWD/DWS/ADS 物理分层规范、表结构设计与 DDL 物化发布' },
  workbench: { group: '数据研发', title: '开发与编排', desc: '作业 DAG 编排、可视化 ETL 转换与单元测试' },
  assets: { group: '数据治理', title: '资产目录', desc: '全域统一资产检索、物理表元数据与治理健康度评分' },
  glossary: { group: '数据治理', title: '业务术语', desc: '企业级业务术语标准词典、同义词管理与全域资产绑定' },
  lineage: { group: '数据治理', title: '数据血缘', desc: '6 类资产全链路图谱、字段级影响评估（What-If）与 OpenLineage' },
  quality: { group: '数据治理', title: '数据质量', desc: '质量评分驾驶舱、DQC 门禁监控、异常工单与跨库对账' },
  security: { group: '数据治理', title: '数据安全', desc: '敏感数据发现分级、RLS/CLS 脱敏策略、权限审批与水印溯源' },
  models: { group: '语义与指标', title: '语义模型', desc: '星型语义模型配置、维表关联、字段维度与 DWS 预聚合加速' },
  metrics: { group: '语义与指标', title: '指标管理', desc: '原子/派生/复合指标口径建模、YAML 热加载与版本回滚' },
  adhoc: { group: '数据应用', title: '自助分析', desc: '多维交叉透视（OLAP）、时间粒度下钻与只读 SQL 探索' },
  reports: { group: '数据应用', title: '电子表格', desc: '类 Excel 网格设计器、双向父子格扩展、公式预警与多格式导出' },
  dashboards: { group: '数据应用', title: '数据看板', desc: '12 列自由画布、多端响应式布局、跨图联动与独立 H5 分享' },
  'data-service': { group: '数据应用', title: '数据服务', desc: 'API 工厂、开放网关授权（AppKey/AppSecret）与 SLA 监控' },
  scheduler: { group: '运维中心', title: '调度与补数', desc: '定时调度总控、日期区间补数与飞书/钉钉失败告警' },
  cluster: { group: '运维中心', title: '集群监控', desc: '分布式节点 CPU/JVM 水位监控、过载保护与排空维护' },
};

const wideWorkspaceMenus = new Set(['adhoc', 'reports', 'dashboards', 'workbench', 'lineage', 'modeling']);
const isWideWorkspace = computed(() => wideWorkspaceMenus.has(activeMenu.value));
const currentPageMeta = computed(() => pageMetaMap[activeMenu.value] || pageMetaMap.overview);
const siderTheme = computed(() => (isDark.value || styleTheme.value === 'business' ? 'dark' : 'light'));

const quickJumpVisible = ref(false);
const quickJumpQuery = ref('');
const quickJumpIndex = ref(0);
const quickJumpInputRef = ref<HTMLInputElement | null>(null);

const filteredQuickJumpItems = computed(() => {
  const q = quickJumpQuery.value.trim().toLowerCase();
  const all = validMenus.map((key) => ({ key, ...pageMetaMap[key] }));
  if (!q) {
    const recentSet = new Set(recentVisits.value);
    const recentFirst = recentVisits.value
      .filter((k) => validMenus.includes(k) && pageMetaMap[k])
      .map((key) => ({ key, ...pageMetaMap[key], group: '最近访问' }));
    const rest = all.filter((item) => !recentSet.has(item.key));
    return [...recentFirst, ...rest];
  }
  return all.filter(
    (item) =>
      item.title.toLowerCase().includes(q) ||
      item.group.toLowerCase().includes(q) ||
      item.desc.toLowerCase().includes(q) ||
      item.key.toLowerCase().includes(q)
  );
});

watch(quickJumpQuery, () => {
  quickJumpIndex.value = 0;
});

function openQuickJump() {
  quickJumpQuery.value = '';
  quickJumpIndex.value = 0;
  quickJumpVisible.value = true;
  nextTick(() => quickJumpInputRef.value?.focus());
}

function moveQuickJump(delta: number) {
  const len = filteredQuickJumpItems.value.length;
  if (!len) return;
  quickJumpIndex.value = (quickJumpIndex.value + delta + len) % len;
}

function selectQuickJump(key: string) {
  quickJumpVisible.value = false;
  setMenu(key);
}

function confirmQuickJump() {
  const item = filteredQuickJumpItems.value[quickJumpIndex.value];
  if (item) selectQuickJump(item.key);
}

function handleGlobalKeydown(e: KeyboardEvent) {
  if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
    e.preventDefault();
    if (quickJumpVisible.value) {
      quickJumpVisible.value = false;
    } else {
      openQuickJump();
    }
  }
}

function applyTheme() {
  document.documentElement.setAttribute('data-style', styleTheme.value);
  localStorage.setItem('mini-dmp-style', styleTheme.value);
}

function toggleDark() {
  isDark.value = !isDark.value;
  if (isDark.value) {
    document.body.setAttribute('arco-theme', 'dark');
  } else {
    document.body.removeAttribute('arco-theme');
  }
  localStorage.setItem('mini-dmp-dark', String(isDark.value));
}

function handleHashChange() {
  viewError.value = null;
  const share = parseStandaloneDashboardShare();
  standaloneDashboardCode.value = share.code;
  isEmbedShareMode.value = share.embed;
  const next = readHashMenu();
  activeMenu.value = next;
  if (menuParentMap[next]) {
    openSubMenus.value = [menuParentMap[next]];
  }
}

onMounted(() => {
  const savedStyle = localStorage.getItem('mini-dmp-style');
  if (savedStyle === 'business' || savedStyle === 'modern') {
    styleTheme.value = savedStyle;
  }
  if (localStorage.getItem('mini-dmp-dark') === 'true') {
    isDark.value = true;
    document.body.setAttribute('arco-theme', 'dark');
  }
  applyTheme();
  window.addEventListener('hashchange', handleHashChange);
  window.addEventListener('keydown', handleGlobalKeydown);
});

onUnmounted(() => {
  window.removeEventListener('hashchange', handleHashChange);
  window.removeEventListener('keydown', handleGlobalKeydown);
});
</script>

<style scoped>
.dmp-standalone-shell {
  min-height: 100vh;
  width: 100%;
  background: var(--dmp-bg, #f2f3f5);
  padding: env(safe-area-inset-top, 0px) 12px calc(16px + env(safe-area-inset-bottom, 0px));
  box-sizing: border-box;
  overflow-x: hidden;
}
@media (max-width: 768px) {
  .dmp-standalone-shell {
    padding: env(safe-area-inset-top, 0px) 8px calc(14px + env(safe-area-inset-bottom, 0px));
  }
}
.dmp-shell {
  height: 100vh;
}
.dmp-sider {
  border-right: 1px solid var(--dmp-border);
  box-shadow: 1px 0 6px rgba(15, 23, 42, 0.025);
}
.dmp-brand {
  height: 52px;
  padding: 0 16px;
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  border-bottom: 1px solid rgba(128, 128, 128, 0.12);
}
.dmp-brand-meta {
  display: flex;
  flex-direction: column;
  line-height: 1.15;
}
.dmp-brand-text {
  font-size: 15px;
  font-weight: 700;
  letter-spacing: -0.2px;
}
.dmp-brand-sub {
  font-size: 10.5px;
  opacity: 0.52;
  margin-top: 2px;
  letter-spacing: 0.3px;
}
.dmp-nav-wrap {
  padding: 8px 6px;
}
.dmp-menu :deep(.arco-menu-item),
.dmp-menu :deep(.arco-menu-inline-header) {
  border-radius: 7px;
  margin-bottom: 2px;
  font-size: 13px;
}
.dmp-menu :deep(.arco-menu-selected) {
  position: relative;
  font-weight: 600;
}
.dmp-menu :deep(.arco-menu-selected)::before {
  content: '';
  position: absolute;
  left: 0;
  top: 7px;
  bottom: 7px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--dmp-accent);
}
.dmp-header {
  height: 52px;
  padding: 0 20px;
  background: var(--dmp-surface);
  border-bottom: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.dmp-header-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.dmp-header-group {
  font-size: 12.5px;
  color: var(--dmp-text-muted);
  white-space: nowrap;
}
.dmp-header-sep {
  font-size: 12px;
  color: var(--dmp-border-strong);
}
.dmp-header-title {
  font-size: 15px;
  font-weight: 600;
  letter-spacing: -0.2px;
  color: var(--dmp-text);
  white-space: nowrap;
}
.dmp-header-desc {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  margin-left: 6px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dmp-cmd-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 28px;
  padding: 0 8px 0 10px;
  border-radius: 6px;
  border: 1px solid var(--dmp-border-strong);
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}
.dmp-cmd-trigger:hover {
  border-color: var(--dmp-accent);
  color: var(--dmp-text);
  background: var(--dmp-surface);
}
.dmp-kbd {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 10.5px;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  color: var(--dmp-text-muted);
}
.dmp-env-pill {
  display: flex;
  align-items: center;
  gap: 2px;
  height: 28px;
  padding: 0 4px 0 9px;
  border-radius: 6px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.dmp-env-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex-shrink: 0;
}
.dmp-env-pill.env-dev .dmp-env-dot {
  background: #10b981;
}
.dmp-env-pill.env-test .dmp-env-dot {
  background: #f59e0b;
}
.dmp-env-pill.env-prod .dmp-env-dot {
  background: #ef4444;
}
.dmp-content {
  padding: 18px 22px;
  overflow-y: auto;
  background: var(--dmp-bg);
}
.dmp-content.is-wide-workspace {
  padding: 12px 16px;
}
.dmp-content-inner {
  max-width: 1520px;
  margin: 0 auto;
}
.dmp-content-inner.is-wide-workspace {
  max-width: none;
}
.dmp-cmd-box {
  display: flex;
  flex-direction: column;
}
.dmp-cmd-input-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--dmp-border);
}
.dmp-cmd-input {
  flex: 1;
  border: none;
  outline: none;
  background: transparent;
  font-size: 13.5px;
  color: var(--dmp-text);
}
.dmp-cmd-list {
  max-height: 360px;
  overflow-y: auto;
  padding: 6px;
}
.dmp-cmd-item {
  padding: 9px 12px;
  border-radius: 7px;
  cursor: pointer;
  transition: background-color 0.12s ease;
}
.dmp-cmd-item.is-active {
  background: var(--dmp-accent-soft);
}
.dmp-cmd-item-main {
  display: flex;
  align-items: center;
  gap: 8px;
}
.dmp-cmd-item-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--dmp-text);
}
.dmp-cmd-item.is-current .dmp-cmd-item-title {
  color: var(--dmp-accent);
}
.dmp-cmd-item-group {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  color: var(--dmp-text-secondary);
}
.dmp-cmd-item-desc {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
.dmp-cmd-empty {
  padding: 28px 16px;
  text-align: center;
  color: var(--dmp-text-muted);
  font-size: 13px;
}
</style>

<style>
@media print {
  @page {
    size: A4 landscape;
    margin: 10mm;
  }
  html,
  body,
  #app,
  .dmp-shell,
  .arco-layout,
  .dmp-content,
  .dmp-content-inner {
    height: auto !important;
    min-height: 0 !important;
    max-width: none !important;
    width: 100% !important;
    overflow: visible !important;
    margin: 0 !important;
    padding: 0 !important;
    background: #ffffff !important;
    box-shadow: none !important;
  }
  .dmp-sider,
  .dmp-header,
  .arco-layout-sider,
  .arco-layout-header,
  .no-print {
    display: none !important;
  }
}
</style>
