<template>
  <a-layout class="dmp-shell">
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
          :selected-keys="[activeMenu]"
          :theme="siderTheme"
          class="dmp-menu"
          @menu-item-click="setMenu($event)"
        >
          <a-menu-item key="overview">
            <template #icon><icon-dashboard /></template>
            平台总览
          </a-menu-item>

          <div v-if="!collapsed" class="dmp-menu-group-label">接入与开发</div>
          <a-menu-item key="datasources">
            <template #icon><icon-storage /></template>
            数据源管理
          </a-menu-item>
          <a-menu-item key="integration">
            <template #icon><icon-swap /></template>
            数据同步
          </a-menu-item>
          <a-menu-item key="workbench">
            <template #icon><icon-branch /></template>
            数据开发
          </a-menu-item>

          <div v-if="!collapsed" class="dmp-menu-group-label">建模与指标</div>
          <a-menu-item key="models">
            <template #icon><icon-relation /></template>
            数仓建模
          </a-menu-item>
          <a-menu-item key="metrics">
            <template #icon><icon-bar-chart /></template>
            指标体系
          </a-menu-item>

          <div v-if="!collapsed" class="dmp-menu-group-label">数据应用</div>
          <a-menu-item key="adhoc">
            <template #icon><icon-search /></template>
            即席查询
          </a-menu-item>
          <a-menu-item key="reports">
            <template #icon><icon-file /></template>
            中国式报表
          </a-menu-item>
          <a-menu-item key="data-apps">
            <template #icon><icon-apps /></template>
            应用中心
          </a-menu-item>

          <div v-if="!collapsed" class="dmp-menu-group-label">资产与治理</div>
          <a-menu-item key="assets">
            <template #icon><icon-layers /></template>
            资产目录
          </a-menu-item>
          <a-menu-item key="lineage">
            <template #icon><icon-mind-mapping /></template>
            数据血缘
          </a-menu-item>
          <a-menu-item key="quality">
            <template #icon><icon-check-circle /></template>
            数据质量
          </a-menu-item>
          <a-menu-item key="security">
            <template #icon><icon-safe /></template>
            数据安全
          </a-menu-item>

          <div v-if="!collapsed" class="dmp-menu-group-label">调度与运维</div>
          <a-menu-item key="scheduler">
            <template #icon><icon-schedule /></template>
            运维中心
          </a-menu-item>
          <a-menu-item key="cluster">
            <template #icon><icon-desktop /></template>
            集群监控
          </a-menu-item>
        </a-menu>
      </div>
    </a-layout-sider>

    <a-layout>
      <a-layout-header class="dmp-header">
        <div class="dmp-header-left">
          <span class="dmp-header-title">{{ currentPageMeta.title }}</span>
          <span class="dmp-header-desc">{{ currentPageMeta.desc }}</span>
        </div>
        <a-space size="medium">
          <div class="dmp-env-pill" :class="`env-${activeEnv.toLowerCase()}`">
            <span class="dmp-env-dot" />
            <a-select v-model="activeEnv" size="mini" :bordered="false" style="width: 106px" @change="onSwitchEnv">
              <a-option value="DEV">DEV · 开发</a-option>
              <a-option value="TEST">TEST · 测试</a-option>
              <a-option value="PROD">PROD · 生产</a-option>
            </a-select>
            <a-button size="mini" type="text" @click="envDrawerVisible = true">发布</a-button>
          </div>
          <a-radio-group v-model="styleTheme" type="button" size="small" @change="applyTheme">
            <a-radio value="modern">现代极简</a-radio>
            <a-radio value="business">经典商务</a-radio>
          </a-radio-group>
          <a-tooltip :content="isDark ? '切换浅色模式' : '切换深色模式'">
            <a-button size="small" shape="circle" @click="toggleDark">
              <icon-moon-fill v-if="!isDark" />
              <icon-sun-fill v-else />
            </a-button>
          </a-tooltip>
        </a-space>
      </a-layout-header>

      <a-layout-content class="dmp-content">
        <div class="dmp-content-inner">
          <AsyncViewState v-if="viewError" mode="error" :message="viewError" />
          <template v-else>
            <OverviewPlaygroundView v-if="activeMenu === 'overview'" @navigate="setMenu" />
            <DatasourcesView v-else-if="activeMenu === 'datasources'" />
            <DataIntegrationView v-else-if="activeMenu === 'integration'" />
            <WorkbenchView v-else-if="activeMenu === 'workbench'" />
            <AdhocWorkbenchView v-else-if="activeMenu === 'adhoc'" :initial-app="adhocTargetApp" @navigate="setMenu" />
            <ChineseReportView v-else-if="activeMenu === 'reports'" />
            <DataAppsView v-else-if="activeMenu === 'data-apps'" @navigate="setMenu" @open-adhoc="openAdhocWithApp" />
            <AssetsView v-else-if="activeMenu === 'assets'" @trace-lineage="openLineageForNode" @navigate="setMenu" />
            <SchedulerView v-else-if="activeMenu === 'scheduler'" default-tab="jobs" @navigate="setMenu" />
            <SchedulerView v-else-if="activeMenu === 'cluster'" default-tab="cluster" @navigate="setMenu" />
            <DataModelsView v-else-if="activeMenu === 'models'" @navigate="setMenu" />
            <MetricsView v-else-if="activeMenu === 'metrics'" @navigate="setMenu" />
            <LineageView v-else-if="activeMenu === 'lineage'" :initial-node="lineageTargetNode" @navigate="setMenu" />
            <QualityView v-else-if="activeMenu === 'quality'" />
            <SecurityView v-else-if="activeMenu === 'security'" />
          </template>
        </div>
      </a-layout-content>
    </a-layout>
    <EnvironmentDrawer v-model:visible="envDrawerVisible" :current-env="activeEnv" @switch-env="onSwitchEnv" />
  </a-layout>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, h, onErrorCaptured, onMounted, onUnmounted, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import MiniDmpLogo from './components/MiniDmpLogo.vue';
import EnvironmentDrawer from './components/EnvironmentDrawer.vue';
import AsyncViewState from './components/AsyncViewState.vue';
import { getActiveEnv } from './api/client';
import type { SavedDataApp } from './utils/dataAppsStore';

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
const WorkbenchView = lazyView(() => import('./views/WorkbenchView.vue'));
const AdhocWorkbenchView = lazyView(() => import('./views/AdhocWorkbenchView.vue'));
const ChineseReportView = lazyView(() => import('./views/ChineseReportView.vue'));
const DataAppsView = lazyView(() => import('./views/DataAppsView.vue'));
const AssetsView = lazyView(() => import('./views/AssetsView.vue'));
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
  'workbench',
  'models',
  'metrics',
  'adhoc',
  'reports',
  'data-apps',
  'assets',
  'lineage',
  'quality',
  'security',
  'scheduler',
  'cluster',
];

function readHashMenu() {
  const h = window.location.hash.replace(/^#\/?/, '').replace(/\?.*$/, '').trim();
  if (h === 'governance') return 'lineage';
  return validMenus.includes(h) ? h : 'overview';
}
const activeMenu = ref(readHashMenu());
const lineageTargetNode = ref('');
const adhocTargetApp = ref<SavedDataApp | null>(null);
const styleTheme = ref<'modern' | 'business'>('modern');
const isDark = ref(false);
const activeEnv = ref<string>(getActiveEnv());
const envDrawerVisible = ref(false);
const viewError = ref<string | null>(null);

onErrorCaptured((err) => {
  viewError.value = err instanceof Error ? err.message : String(err || '页面渲染异常');
  return false;
});

function setMenu(menu: string) {
  const target = menu === 'governance' ? 'quality' : menu;
  if (!validMenus.includes(target)) return;
  viewError.value = null;
  activeMenu.value = target;
  if (window.location.hash !== `#/${target}`) {
    window.location.hash = `#/${target}`;
  }
}

function openLineageForNode(nodeId: string) {
  lineageTargetNode.value = nodeId;
  setMenu('lineage');
}

function openAdhocWithApp(app: SavedDataApp) {
  adhocTargetApp.value = { ...app };
  setMenu('adhoc');
}

function onSwitchEnv(env: any) {
  const code = String(env || 'PROD');
  activeEnv.value = code;
  localStorage.setItem('mini-dmp-env', code);
  Message.info(`已切换至 ${code} 环境（ETL 运行将自动按该环境规则隔离 Schema 与变量）`);
}

const pageMetaMap: Record<string, { title: string; desc: string }> = {
  overview: { title: '平台总览', desc: '中台资产全景、查询性能监控与语义调用审计' },
  datasources: { title: '数据源管理', desc: '多引擎数据库连接纳管、探活与只读 SQL 调试' },
  integration: { title: '数据同步', desc: '离线批量入仓/共享同步与 Oracle/MySQL/PG 实时 CDC' },
  workbench: { title: '数据开发', desc: '作业 DAG 编排、可视化 ETL 转换、单元测试与 MDI 批量模板' },
  models: { title: '数仓建模', desc: '星型模型可视化配置、维表关联与 DWS 预聚合加速' },
  metrics: { title: '指标体系', desc: '统一业务口径建模、YAML 热加载与版本回滚' },
  adhoc: { title: '即席查询', desc: '多维交叉透视（OLAP）、时间粒度下钻、同比环比与只读 SQL 探索' },
  reports: { title: '中国式报表', desc: '自研类 Excel 网格设计器、双向父子格扩展、多级表头、公式预警与合并导出' },
  'data-apps': { title: '应用中心', desc: '已沉淀分析看板卡片、下钻联动与 REST 数据服务 API 网关' },
  assets: { title: '资产目录', desc: '分层物理表检索、实时数据抽样与字段敏感分级' },
  lineage: { title: '数据血缘', desc: '双向全景血缘图谱、指标全链路溯源与 SQL 自动解析注册' },
  quality: { title: '数据质量', desc: 'DQC 表级质量门禁、模板校验与 ODS 跨库对账智能补齐' },
  security: { title: '数据安全', desc: '行级数据隔离（RLS）与列级动态脱敏（CLS）策略' },
  scheduler: { title: '运维中心', desc: '定时调度总控、日期区间补数与飞书/钉钉失败告警' },
  cluster: { title: '集群监控', desc: '分布式节点 CPU/JVM 水位监控、过载保护与排空维护' },
};

const currentPageMeta = computed(() => pageMetaMap[activeMenu.value] || pageMetaMap.overview);
const siderTheme = computed(() => (isDark.value || styleTheme.value === 'business' ? 'dark' : 'light'));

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
  activeMenu.value = readHashMenu();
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
});

onUnmounted(() => {
  window.removeEventListener('hashchange', handleHashChange);
});
</script>

<style scoped>
.dmp-shell {
  height: 100vh;
}
.dmp-sider {
  border-right: 1px solid var(--dmp-border);
  box-shadow: 2px 0 8px rgba(15, 23, 42, 0.02);
}
.dmp-brand {
  height: 60px;
  padding: 0 18px;
  display: flex;
  align-items: center;
  gap: 11px;
  cursor: pointer;
  border-bottom: 1px solid rgba(128, 128, 128, 0.12);
}
.dmp-brand-meta {
  display: flex;
  flex-direction: column;
  line-height: 1.15;
}
.dmp-brand-text {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.2px;
}
.dmp-brand-sub {
  font-size: 11px;
  opacity: 0.55;
  margin-top: 2px;
}
.dmp-nav-wrap {
  padding: 8px 6px;
}
.dmp-menu-group-label {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.5px;
  opacity: 0.45;
  padding: 12px 14px 4px;
}
.dmp-menu :deep(.arco-menu-item) {
  border-radius: 8px;
  margin-bottom: 2px;
}
.dmp-header {
  height: 60px;
  padding: 0 24px;
  background: var(--dmp-surface);
  border-bottom: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.dmp-header-left {
  display: flex;
  align-items: baseline;
  gap: 12px;
}
.dmp-header-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--dmp-text);
}
.dmp-header-desc {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
}
.dmp-env-pill {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 2px 6px 2px 10px;
  border-radius: 999px;
  border: 1.5px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.dmp-env-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}
.dmp-env-pill.env-dev {
  border-color: rgba(0, 180, 42, 0.45);
  background: rgba(0, 180, 42, 0.06);
}
.dmp-env-pill.env-dev .dmp-env-dot {
  background: #00b42a;
}
.dmp-env-pill.env-test {
  border-color: rgba(255, 125, 0, 0.45);
  background: rgba(255, 125, 0, 0.07);
}
.dmp-env-pill.env-test .dmp-env-dot {
  background: #ff7d00;
}
.dmp-env-pill.env-prod {
  border-color: rgba(245, 63, 63, 0.45);
  background: rgba(245, 63, 63, 0.06);
}
.dmp-env-pill.env-prod .dmp-env-dot {
  background: #f53f3f;
}
.dmp-content {
  padding: 22px 24px;
  overflow-y: auto;
  background: var(--dmp-bg);
}
.dmp-content-inner {
  max-width: 1440px;
  margin: 0 auto;
}
</style>
