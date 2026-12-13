<template>
  <div class="ov-portal">
    <!-- 顶部欢迎与最近访问条 -->
    <div class="ov-hero">
      <div class="ov-hero-left">
        <div class="ov-hero-title">{{ greeting }}，欢迎回到数据中台</div>
        <div class="ov-hero-sub">统一管理数据资产、建模口径、多维分析与数据服务</div>
      </div>
      <div class="ov-hero-actions">
        <a-button size="small" :loading="loading" @click="loadAll">
          <template #icon><icon-refresh /></template>
          刷新数据
        </a-button>
        <a-button type="primary" size="small" @click="emit('navigate', 'adhoc')">
          开始自助分析
        </a-button>
      </div>
    </div>

    <!-- 最近访问快捷胶囊 -->
    <div v-if="recentItems.length" class="ov-recent-bar">
      <span class="ov-recent-label">最近访问</span>
      <div class="ov-recent-pills">
        <button
          v-for="item in recentItems"
          :key="item.key"
          type="button"
          class="ov-recent-pill"
          @click="emit('navigate', item.key)"
        >
          <span>{{ item.title }}</span>
          <span class="ov-recent-arrow">→</span>
        </button>
      </div>
    </div>

    <!-- 骨架屏（首次加载防闪烁） -->
    <template v-if="initialLoading">
      <a-row :gutter="14" style="margin-bottom: 14px">
        <a-col v-for="n in 4" :key="n" :xs="12" :sm="6">
          <div class="dmp-card">
            <a-skeleton animation>
              <a-skeleton-line :rows="2" :widths="['45%', '30%']" />
            </a-skeleton>
          </div>
        </a-col>
      </a-row>
      <div class="dmp-card" style="margin-bottom: 14px">
        <a-skeleton animation>
          <a-skeleton-line :rows="3" :widths="['25%', '100%', '85%']" />
        </a-skeleton>
      </div>
    </template>

    <template v-else>
      <!-- 核心资产指标条（克制单色图标 + 悬停反馈） -->
      <a-row :gutter="14" style="margin-bottom: 14px">
        <a-col v-for="card in assetCards" :key="card.menu" :xs="12" :sm="6">
          <div class="dmp-card ov-stat-card" @click="emit('navigate', card.menu)">
            <div class="ov-stat-top">
              <span class="ov-stat-label">{{ card.label }}</span>
              <span class="ov-stat-icon">
                <component :is="card.icon" />
              </span>
            </div>
            <div class="ov-stat-bottom">
              <span class="ov-stat-value">{{ card.value }}</span>
              <span class="ov-stat-link">查看 →</span>
            </div>
          </div>
        </a-col>
      </a-row>

      <!-- 查询引擎运行遥测条 -->
      <div class="dmp-card ov-telemetry-card" style="margin-bottom: 14px">
        <div class="ov-telemetry-header">
          <span class="ov-section-title">语义查询引擎运行态势</span>
          <span class="ov-telemetry-meta">活跃缓存 {{ auditStats.cacheEntries }} 条</span>
        </div>
        <a-row :gutter="16">
          <a-col :xs="12" :sm="6">
            <div class="ov-metric-cell">
              <div class="ov-metric-label">累计语义查询</div>
              <div class="ov-metric-val">{{ auditStats.totalQueries }} <span class="ov-unit">次</span></div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="6">
            <div class="ov-metric-cell">
              <div class="ov-metric-label">Hazelcast 缓存命中率</div>
              <div class="ov-metric-val">{{ auditStats.cacheHitRate }}<span class="ov-unit">%</span></div>
              <div class="ov-bar-track">
                <div class="ov-bar-fill" :style="{ width: Math.min(100, auditStats.cacheHitRate) + '%' }" />
              </div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="6">
            <div class="ov-metric-cell">
              <div class="ov-metric-label">DWS 预聚合命中率</div>
              <div class="ov-metric-val">{{ auditStats.preAggHitRate }}<span class="ov-unit">%</span></div>
              <div class="ov-bar-track">
                <div class="ov-bar-fill is-subtle" :style="{ width: Math.min(100, auditStats.preAggHitRate) + '%' }" />
              </div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="6">
            <div class="ov-metric-cell">
              <div class="ov-metric-label">P95 响应耗时</div>
              <div class="ov-metric-val">{{ auditStats.p95DurationMs }} <span class="ov-unit">ms</span></div>
            </div>
          </a-col>
        </a-row>
      </div>

      <!-- 常用工作台入口 -->
      <a-row :gutter="14" style="margin-bottom: 14px">
        <a-col v-for="entry in shortcutEntries" :key="entry.menu" :xs="12" :sm="6">
          <div class="dmp-card ov-shortcut-card" @click="emit('navigate', entry.menu)">
            <div class="ov-shortcut-head">
              <span class="ov-shortcut-title">{{ entry.title }}</span>
              <span class="ov-shortcut-tag">{{ entry.tag }}</span>
            </div>
            <div class="ov-shortcut-desc">{{ entry.desc }}</div>
          </div>
        </a-col>
      </a-row>

      <!-- 最近语义查询审计 -->
      <div class="dmp-card">
        <div class="ov-table-header">
          <div>
            <div class="ov-section-title">最近语义查询审计</div>
            <div class="ov-table-sub">实时记录自助分析、看板与开放 API 的语义路由和缓存命中情况</div>
          </div>
          <a-space size="small">
            <a-button size="small" @click="emit('navigate', 'dashboards')">数据看板</a-button>
            <a-button size="small" @click="emit('navigate', 'data-service')">数据服务 API</a-button>
          </a-space>
        </div>

        <EmptyState
          v-if="!auditLogs.length"
          variant="chart"
          title="暂无语义查询记录"
          description="前往自助分析发起一次多维透视或 SQL 探索后，这里将实时呈现引擎路由与耗时统计。"
          primary-text="前往自助分析"
          secondary-text="查看数据模型"
          @primary="emit('navigate', 'adhoc')"
          @secondary="emit('navigate', 'models')"
        />

        <a-table
          v-else
          :data="auditLogs"
          :pagination="{ pageSize: 8 }"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="Trace ID" :width="126">
              <template #cell="{ record }">
                <span class="ov-mono">{{ record.trace_id }}</span>
              </template>
            </a-table-column>
            <a-table-column title="数据模型" data-index="model_code" :width="150" />
            <a-table-column title="请求指标" data-index="requested_metrics" ellipsis tooltip />
            <a-table-column title="引擎路由" :width="145">
              <template #cell="{ record }">
                <a-tag v-if="record.hit_pre_agg" size="small" color="arcoblue" bordered>{{ record.hit_pre_agg }}</a-tag>
                <a-tag v-else size="small" bordered>明细动态 Join</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="缓存" :width="86">
              <template #cell="{ record }">
                <a-tag :color="record.hit_cache ? 'green' : undefined" size="small" bordered>
                  {{ record.hit_cache ? '命中' : '未命中' }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="行数" data-index="row_count" :width="72" align="right" />
            <a-table-column title="耗时" :width="88" align="right">
              <template #cell="{ record }">{{ record.duration_ms }} ms</template>
            </a-table-column>
            <a-table-column title="时间" data-index="created_at" :width="168" />
          </template>
        </a-table>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import EmptyState from '../components/EmptyState.vue';
import { useRecentVisits } from '../composables/useRecentVisits';

const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

const { recentVisits } = useRecentVisits();

const menuTitleMap: Record<string, string> = {
  datasources: '数据源管理',
  integration: '数据集成',
  workbench: '开发与编排',
  models: '语义模型',
  metrics: '指标管理',
  glossary: '业务术语',
  assets: '资产目录',
  lineage: '数据血缘',
  quality: '数据质量',
  security: '数据安全',
  adhoc: '自助分析',
  reports: '电子表格',
  dashboards: '数据看板',
  'data-service': '数据服务',
  scheduler: '调度与补数',
  cluster: '集群监控',
};

const recentItems = computed(() =>
  recentVisits.value
    .filter((k) => Boolean(menuTitleMap[k]))
    .map((k) => ({ key: k, title: menuTitleMap[k] }))
);

const greeting = computed(() => {
  const h = new Date().getHours();
  if (h < 12) return '上午好';
  if (h < 18) return '下午好';
  return '晚上好';
});

const initialLoading = ref(true);
const loading = ref(false);
const stats = reactive({ datasources: 0, tables: 0, metrics: 0, dqcRules: 0 });
const auditStats = reactive({ totalQueries: 0, cacheHitRate: 0, preAggHitRate: 0, p95DurationMs: 0, cacheEntries: 0 });
const auditLogs = ref<any[]>([]);

const assetCards = computed(() => [
  { menu: 'datasources', label: '已纳管数据源', value: stats.datasources, icon: 'icon-storage' },
  { menu: 'assets', label: '数据表资产', value: stats.tables, icon: 'icon-layers' },
  { menu: 'metrics', label: '已发布指标', value: stats.metrics, icon: 'icon-bar-chart' },
  { menu: 'quality', label: 'DQC 质量规则', value: stats.dqcRules, icon: 'icon-check-circle' },
]);

const shortcutEntries = [
  {
    menu: 'adhoc',
    title: '自助分析',
    tag: 'OLAP',
    desc: '拖拽维度与指标构建多维透视、趋势分析与只读 SQL 探索',
  },
  {
    menu: 'reports',
    title: '电子表格',
    tag: '报表',
    desc: '类 Excel 网格设计器、复杂表头扩展、公式预警与导出',
  },
  {
    menu: 'dashboards',
    title: '数据看板',
    tag: '门户',
    desc: '12 列自由画布、跨图联动筛选、权限视角与 H5 分享',
  },
  {
    menu: 'workbench',
    title: '开发与编排',
    tag: 'ETL',
    desc: '可视化作业 DAG 编排、数据转换流与定时调度发布',
  },
];

async function loadAll() {
  loading.value = true;
  try {
    const [ds, tb, mt, dqc, audit, logs] = await Promise.all([
      dmpApi.listDatasources(),
      dmpApi.listTables(),
      dmpApi.listMetrics(),
      dmpApi.listDqcRules(),
      dmpApi.getAuditStats(),
      dmpApi.listAuditLogs(20),
    ]);
    stats.datasources = ds.items.length;
    stats.tables = tb.items.length;
    stats.metrics = mt.items.length;
    stats.dqcRules = dqc.items.length;
    Object.assign(auditStats, audit);
    auditLogs.value = logs.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载平台概览失败，请确认 8090 后端已启动');
  } finally {
    loading.value = false;
    initialLoading.value = false;
  }
}

onMounted(() => {
  loadAll();
});
</script>

<style scoped>
.ov-portal {
  display: flex;
  flex-direction: column;
}
.ov-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.ov-hero-title {
  font-size: 18px;
  font-weight: 600;
  letter-spacing: -0.3px;
  color: var(--dmp-text);
}
.ov-hero-sub {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
.ov-hero-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.ov-recent-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.ov-recent-label {
  font-size: 12px;
  color: var(--dmp-text-muted);
  white-space: nowrap;
}
.ov-recent-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.ov-recent-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 10px;
  border-radius: 6px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  color: var(--dmp-text-secondary);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}
.ov-recent-pill:hover {
  border-color: var(--dmp-accent);
  color: var(--dmp-accent);
}
.ov-recent-arrow {
  font-size: 11px;
  opacity: 0.5;
}
.ov-stat-card {
  padding: 15px 16px;
  cursor: pointer;
}
.ov-stat-card:hover {
  border-color: var(--dmp-border-strong);
  box-shadow: var(--dmp-shadow-md);
}
.ov-stat-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.ov-stat-label {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  font-weight: 500;
}
.ov-stat-icon {
  width: 28px;
  height: 28px;
  border-radius: 7px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  color: var(--dmp-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 14px;
}
.ov-stat-bottom {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}
.ov-stat-value {
  font-size: 26px;
  font-weight: 700;
  line-height: 1.1;
  letter-spacing: -0.5px;
  font-variant-numeric: tabular-nums;
  color: var(--dmp-text);
}
.ov-stat-link {
  font-size: 12px;
  color: var(--dmp-text-muted);
  opacity: 0;
  transition: opacity 0.15s ease, color 0.15s ease;
}
.ov-stat-card:hover .ov-stat-link {
  opacity: 1;
  color: var(--dmp-accent);
}
.ov-telemetry-card {
  padding: 14px 18px 16px;
}
.ov-telemetry-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.ov-section-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
}
.ov-telemetry-meta {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  font-variant-numeric: tabular-nums;
}
.ov-metric-cell {
  padding: 4px 0;
}
.ov-metric-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  margin-bottom: 4px;
}
.ov-metric-val {
  font-size: 20px;
  font-weight: 600;
  color: var(--dmp-text);
  font-variant-numeric: tabular-nums;
}
.ov-unit {
  font-size: 12px;
  font-weight: 400;
  color: var(--dmp-text-muted);
}
.ov-bar-track {
  margin-top: 7px;
  height: 4px;
  border-radius: 999px;
  background: var(--dmp-surface-hover);
  overflow: hidden;
}
.ov-bar-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--dmp-accent);
  transition: width 0.3s ease;
}
.ov-bar-fill.is-subtle {
  background: var(--dmp-text-secondary);
}
.ov-shortcut-card {
  padding: 14px 16px;
  cursor: pointer;
  height: 100%;
}
.ov-shortcut-card:hover {
  border-color: var(--dmp-accent);
  box-shadow: var(--dmp-shadow-md);
}
.ov-shortcut-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}
.ov-shortcut-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
}
.ov-shortcut-tag {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  color: var(--dmp-text-secondary);
}
.ov-shortcut-desc {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  line-height: 1.55;
}
.ov-table-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.ov-table-sub {
  font-size: 12px;
  color: var(--dmp-text-muted);
  margin-top: 2px;
}
.ov-mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
</style>
