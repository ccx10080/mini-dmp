<template>
  <div>
    <!-- 核心资产 KPI 卡片 -->
    <a-row :gutter="16" style="margin-bottom: 18px">
      <a-col :span="6">
        <div class="dmp-kpi-card kpi-click" @click="emit('navigate', 'datasources')">
          <div>
            <div class="dmp-kpi-label">已纳管数据源</div>
            <div class="dmp-kpi-value">{{ stats.datasources }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(22, 93, 255, 0.1); color: #165dff">
            <icon-storage />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card kpi-click" @click="emit('navigate', 'assets')">
          <div>
            <div class="dmp-kpi-label">数据表资产</div>
            <div class="dmp-kpi-value">{{ stats.tables }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(15, 198, 194, 0.12); color: #0fc6c2">
            <icon-layers />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card kpi-click" @click="emit('navigate', 'metrics')">
          <div>
            <div class="dmp-kpi-label">已发布指标</div>
            <div class="dmp-kpi-value">{{ stats.metrics }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(114, 46, 209, 0.1); color: #722ed1">
            <icon-bar-chart />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card kpi-click" @click="emit('navigate', 'quality')">
          <div>
            <div class="dmp-kpi-label">DQC 质量规则</div>
            <div class="dmp-kpi-value">{{ stats.dqcRules }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(255, 125, 0, 0.1); color: #ff7d00">
            <icon-check-circle />
          </div>
        </div>
      </a-col>
    </a-row>

    <!-- 查询性能与缓存命中实时监控条 -->
    <div class="dmp-card" style="margin-bottom: 18px; padding: 14px 22px">
      <a-row :gutter="16" align="center">
        <a-col :span="4">
          <div class="dmp-kpi-label" style="margin-bottom: 2px">累计语义查询</div>
          <div style="font-size: 18px; font-weight: 600">{{ auditStats.totalQueries }} 次</div>
        </a-col>
        <a-col :span="5">
          <div class="dmp-kpi-label" style="margin-bottom: 2px">Hazelcast 缓存命中率</div>
          <div style="font-size: 18px; font-weight: 600; color: #165dff">{{ auditStats.cacheHitRate }}%</div>
        </a-col>
        <a-col :span="5">
          <div class="dmp-kpi-label" style="margin-bottom: 2px">DWS 预聚合命中率</div>
          <div style="font-size: 18px; font-weight: 600; color: #722ed1">{{ auditStats.preAggHitRate }}%</div>
        </a-col>
        <a-col :span="5">
          <div class="dmp-kpi-label" style="margin-bottom: 2px">P95 响应耗时</div>
          <div style="font-size: 18px; font-weight: 600; color: #00b42a">{{ auditStats.p95DurationMs }} ms</div>
        </a-col>
        <a-col :span="5" style="text-align: right">
          <a-space>
            <a-tag color="arcoblue" bordered>活跃缓存 {{ auditStats.cacheEntries }} 条</a-tag>
            <a-button size="mini" @click="loadAll">刷新</a-button>
          </a-space>
        </a-col>
      </a-row>
    </div>

    <!-- 快捷工作入口 -->
    <a-row :gutter="16" style="margin-bottom: 18px">
      <a-col :span="6">
        <div class="dmp-card shortcut-card" @click="emit('navigate', 'adhoc')">
          <div class="shortcut-title">即席查询 · 多维分析</div>
          <div class="shortcut-desc">拖拽式行/列交叉透视、趋势折线与只读 SQL 探索</div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-card shortcut-card" @click="emit('navigate', 'data-apps')">
          <div class="shortcut-title">数据应用与 API 服务</div>
          <div class="shortcut-desc">实时分析看板卡片、REST 数据接口与一键代码生成</div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-card shortcut-card" @click="emit('navigate', 'workbench')">
          <div class="shortcut-title">数据开发 · ETL 与 DAG</div>
          <div class="shortcut-desc">可视化流式 ETL 转换、作业编排与元数据批量注入</div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-card shortcut-card" @click="emit('navigate', 'integration')">
          <div class="shortcut-title">数据同步 · 离线与 CDC</div>
          <div class="shortcut-desc">多源入仓采集、跨库同步与 Oracle/MySQL 实时 CDC</div>
        </div>
      </a-col>
    </a-row>

    <!-- 最近查询审计记录 -->
    <div class="dmp-card">
      <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px">
        <div class="dmp-section-title" style="margin: 0">最近语义查询审计</div>
        <a-space>
          <a-button size="small" @click="emit('navigate', 'adhoc')">前往即席查询</a-button>
          <a-button size="small" type="primary" @click="emit('navigate', 'data-apps')">进入数据应用</a-button>
        </a-space>
      </div>
      <a-table
        :data="auditLogs"
        :pagination="{ pageSize: 8 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="Trace ID" data-index="trace_id" :width="120" />
          <a-table-column title="数据模型" data-index="model_code" :width="150" />
          <a-table-column title="请求指标" data-index="requested_metrics" ellipsis tooltip />
          <a-table-column title="引擎路由" :width="150">
            <template #cell="{ record }">
              <a-tag v-if="record.hit_pre_agg" size="small" color="purple" bordered>{{ record.hit_pre_agg }}</a-tag>
              <a-tag v-else size="small" color="gray" bordered>明细动态 Join</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="缓存" :width="90">
            <template #cell="{ record }">
              <a-tag :color="record.hit_cache ? 'arcoblue' : 'gray'" size="small" bordered>
                {{ record.hit_cache ? '命中' : '未命中' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="行数" data-index="row_count" :width="75" />
          <a-table-column title="耗时" :width="90">
            <template #cell="{ record }">{{ record.duration_ms }} ms</template>
          </a-table-column>
          <a-table-column title="时间" data-index="created_at" :width="175" />
        </template>
      </a-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

const stats = reactive({ datasources: 0, tables: 0, metrics: 0, dqcRules: 0 });
const auditStats = reactive({ totalQueries: 0, cacheHitRate: 0, preAggHitRate: 0, p95DurationMs: 0, cacheEntries: 0 });
const auditLogs = ref<any[]>([]);

async function loadAll() {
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
  }
}

onMounted(() => {
  loadAll();
});
</script>

<style scoped>
.kpi-click {
  cursor: pointer;
  transition: transform 0.14s ease, border-color 0.14s ease;
}
.kpi-click:hover {
  transform: translateY(-2px);
  border-color: var(--dmp-accent);
}
.shortcut-card {
  padding: 15px 18px;
  cursor: pointer;
  transition: transform 0.14s ease, border-color 0.14s ease;
}
.shortcut-card:hover {
  transform: translateY(-2px);
  border-color: var(--dmp-accent);
}
.shortcut-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
  margin-bottom: 5px;
}
.shortcut-desc {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  line-height: 1.5;
}
</style>
