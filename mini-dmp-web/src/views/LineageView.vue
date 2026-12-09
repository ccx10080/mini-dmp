<template>
  <div class="lineage-page">
    <!-- 顶部 4 个核心指标卡 -->
    <div class="lin-kpi-grid">
      <div class="lin-kpi-card">
        <div class="lin-kpi-label">命中血缘节点</div>
        <div class="lin-kpi-val is-blue">{{ dagLayout.nodes.length }}</div>
        <div class="lin-kpi-sub">覆盖 {{ touchedLayers.length }} 个数仓层级</div>
      </div>
      <div class="lin-kpi-card">
        <div class="lin-kpi-label">血缘依赖边</div>
        <div class="lin-kpi-val">{{ dagLayout.edges.length }}</div>
        <div class="lin-kpi-sub">支持点击节点逐级钻取</div>
      </div>
      <div class="lin-kpi-card">
        <div class="lin-kpi-label">上游 / 下游节点</div>
        <div class="lin-kpi-val">
          <span class="is-cyan">{{ upstreamCount }}</span>
          <span style="margin: 0 6px; opacity: 0.35">/</span>
          <span class="is-purple">{{ downstreamCount }}</span>
        </div>
        <div class="lin-kpi-sub">当前焦点节点的上下游影响面</div>
      </div>
      <div class="lin-kpi-card">
        <div class="lin-kpi-label">当前追踪深度</div>
        <div class="lin-kpi-val">{{ queryForm.depth }} 层</div>
        <div class="lin-kpi-sub">模式：{{ modeLabel }}</div>
      </div>
    </div>

    <!-- 主控栏 -->
    <div class="dmp-card">
      <div class="lin-toolbar">
        <a-space wrap size="small">
          <a-radio-group v-model="queryForm.mode" type="button" size="small" @change="onModeChange">
            <a-radio value="TABLE">表资产血缘</a-radio>
            <a-radio value="COLUMN">字段级影响分析</a-radio>
            <a-radio value="METRIC">指标全链路溯源</a-radio>
          </a-radio-group>

          <a-select
            v-if="queryForm.mode === 'TABLE'"
            v-model="queryForm.nodeId"
            size="small"
            style="width: 300px"
            allow-create
            allow-search
            placeholder="选择资产表或输入节点名"
            @change="queryLineage"
          >
            <a-option v-for="t in tableOptions" :key="t.fullName" :value="t.fullName">
              [{{ t.layer }}] {{ t.fullName }}
            </a-option>
          </a-select>

          <a-select
            v-else-if="queryForm.mode === 'COLUMN'"
            v-model="queryForm.columnId"
            size="small"
            style="width: 340px"
            allow-create
            allow-search
            placeholder="选择字段节点 (schema.table.column)"
            @change="queryLineage"
          >
            <a-option v-for="c in columnOptions" :key="c.columnId" :value="c.columnId">
              [{{ c.layer }}] {{ c.columnId }} (↑{{ c.upstreamCount }} / ↓{{ c.downstreamCount }})
            </a-option>
          </a-select>

          <a-select
            v-else
            v-model="queryForm.metricCode"
            size="small"
            style="width: 300px"
            allow-search
            placeholder="选择指标查看端到端血缘"
            @change="queryLineage"
          >
            <a-option v-for="m in metricOptions" :key="m.metric_code" :value="m.metric_code">
              {{ m.metric_name }} ({{ m.metric_code }})
            </a-option>
          </a-select>

          <a-radio-group
            v-if="queryForm.mode !== 'METRIC'"
            v-model="queryForm.direction"
            type="button"
            size="small"
            @change="queryLineage"
          >
            <a-radio value="BOTH">双向全景</a-radio>
            <a-radio value="UPSTREAM">上游溯源</a-radio>
            <a-radio value="DOWNSTREAM">下游影响</a-radio>
          </a-radio-group>

          <a-select v-model="queryForm.depth" size="small" style="width: 96px" @change="queryLineage">
            <a-option :value="1">深度 1</a-option>
            <a-option :value="2">深度 2</a-option>
            <a-option :value="3">深度 3</a-option>
            <a-option :value="5">深度 5</a-option>
          </a-select>

          <a-button type="primary" size="small" :loading="loading" @click="queryLineage">
            查询血缘
          </a-button>
        </a-space>

        <a-space size="small">
          <a-button type="outline" size="small" @click="openRegisterModal">
            <template #icon><icon-plus /></template>
            SQL 解析注册血缘
          </a-button>
        </a-space>
      </div>

      <!-- 字段级变更影响评估面板 -->
      <div v-if="queryForm.mode === 'COLUMN' && columnImpact" class="lin-impact-panel">
        <div class="lin-impact-head">
          <a-space wrap size="small">
            <span style="font-weight: 600; font-size: 13px">变更影响评估</span>
            <a-tag :color="riskMeta(columnImpact.riskLevel).color" size="small" bordered>
              {{ riskMeta(columnImpact.riskLevel).label }}
            </a-tag>
            <code class="lin-mono" style="color: #165dff; font-weight: 600">{{ columnImpact.rootColumn }}</code>
            <span class="lin-kpi-sub">
              上游来源 {{ columnImpact.upstreamCount }} 个字段 · 下游波及 {{ columnImpact.downstreamCount }} 个字段 / {{ columnImpact.affectedTables?.length || 0 }} 张表
            </span>
          </a-space>
        </div>

        <div class="lin-impact-grid">
          <div class="lin-impact-box">
            <div class="lin-impact-title">受影响下游表 ({{ columnImpact.affectedTables?.length || 0 }})</div>
            <div v-if="columnImpact.affectedTables?.length" class="lin-impact-tags">
              <a-tag
                v-for="t in columnImpact.affectedTables"
                :key="t"
                size="small"
                color="purple"
                bordered
                style="cursor: pointer"
                @click="drillToTable(t)"
              >
                {{ t }}
              </a-tag>
            </div>
            <div v-else class="lin-kpi-sub">无下游依赖表</div>
          </div>

          <div class="lin-impact-box">
            <div class="lin-impact-title">关联受影响 BI 指标 ({{ columnImpact.affectedMetrics?.length || 0 }})</div>
            <div v-if="columnImpact.affectedMetrics?.length" class="lin-impact-tags">
              <a-tag
                v-for="m in columnImpact.affectedMetrics"
                :key="m.metricCode"
                size="small"
                color="orange"
                bordered
                style="cursor: pointer"
                :title="m.formulaExpr"
                @click="drillToMetric(m.metricCode)"
              >
                {{ m.metricName }} ({{ m.metricCode }})
              </a-tag>
            </div>
            <div v-else class="lin-kpi-sub">未关联到受影响指标</div>
          </div>

          <div class="lin-impact-box">
            <div class="lin-impact-title">关联 DQC 质量规则 ({{ columnImpact.affectedDqcRules?.length || 0 }})</div>
            <div v-if="columnImpact.affectedDqcRules?.length" class="lin-impact-tags">
              <a-tag
                v-for="r in columnImpact.affectedDqcRules"
                :key="r.ruleCode"
                size="small"
                :color="r.severity === 'BLOCK' ? 'red' : 'gold'"
                bordered
              >
                {{ r.ruleCode }} [{{ r.severity }}]
              </a-tag>
            </div>
            <div v-else class="lin-kpi-sub">未关联到启用的 DQC 规则</div>
          </div>
        </div>
      </div>

      <!-- 图例与画布控制 -->
      <div class="lin-legend-bar">
        <div class="lin-legend-items">
          <span v-for="item in layerLegends" :key="item.key" class="lin-legend-chip">
            <span class="lin-dot" :style="{ background: item.color }" />
            {{ item.label }}
          </span>
        </div>
        <a-space size="mini">
          <a-button size="mini" @click="zoom = Math.max(0.7, +(zoom - 0.15).toFixed(2))">-</a-button>
          <span class="lin-zoom-text">{{ Math.round(zoom * 100) }}%</span>
          <a-button size="mini" @click="zoom = Math.min(1.45, +(zoom + 0.15).toFixed(2))">+</a-button>
          <a-button size="mini" @click="zoom = 1">重置</a-button>
        </a-space>
      </div>

      <!-- 交互式 SVG 血缘图谱 -->
      <div v-if="dagLayout.nodes.length" class="lin-dag-wrap">
        <div class="lin-svg-scroll">
          <svg
            :width="Math.round(dagLayout.width * zoom)"
            :height="Math.round(dagLayout.height * zoom)"
            :viewBox="`0 0 ${dagLayout.width} ${dagLayout.height}`"
          >
            <defs>
              <marker id="linArrowNormal" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#94a3b8" />
              </marker>
              <marker id="linArrowActive" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#165dff" />
              </marker>
            </defs>

            <path
              v-for="(e, idx) in dagLayout.edges"
              :key="idx"
              :d="e.path"
              fill="none"
              :stroke="isEdgeHighlighted(e) ? '#165dff' : '#94a3b8'"
              :stroke-width="isEdgeHighlighted(e) ? 2.4 : 1.6"
              :opacity="hoveredNodeId && !isEdgeHighlighted(e) ? 0.25 : 0.9"
              :marker-end="isEdgeHighlighted(e) ? 'url(#linArrowActive)' : 'url(#linArrowNormal)'"
            />

            <g
              v-for="n in dagLayout.nodes"
              :key="n.id"
              :transform="`translate(${n.x}, ${n.y})`"
              class="lin-node-g"
              :opacity="hoveredNodeId && !isNodeRelated(n.id) ? 0.35 : 1"
              @mouseenter="hoveredNodeId = n.id"
              @mouseleave="hoveredNodeId = ''"
              @click="selectNode(n)"
            >
              <rect
                :width="nodeWidth"
                height="60"
                rx="9"
                :fill="n.id === focusNodeId ? 'rgba(22,93,255,0.09)' : 'var(--dmp-surface)'"
                :stroke="n.id === focusNodeId || n.id === selectedNode?.id ? '#165dff' : n.color"
                :stroke-width="n.id === focusNodeId || n.id === selectedNode?.id ? 2.2 : 1.3"
              />
              <rect width="5" height="60" rx="3" :fill="n.color" />
              <text x="14" y="20" font-size="10.5" font-weight="700" :fill="n.color">{{ n.badge }}</text>
              <text
                v-if="n.id === focusNodeId"
                :x="nodeWidth - 52"
                y="19"
                font-size="10"
                font-weight="600"
                fill="#165dff"
              >
                焦点节点
              </text>
              <template v-if="n.colName">
                <text x="14" y="37" font-size="10.5" fill="var(--dmp-text-secondary)" font-family="ui-monospace, monospace">
                  {{ truncate(n.tablePart, 31) }}
                </text>
                <text x="14" y="52" font-size="12.5" font-weight="700" fill="var(--dmp-text)" font-family="ui-monospace, monospace">
                  .{{ truncate(n.colName, 26) }}
                </text>
              </template>
              <text v-else x="14" y="43" font-size="12" fill="var(--dmp-text)" font-family="ui-monospace, monospace">
                {{ truncate(n.id, 28) }}
              </text>
              <title>{{ n.id }}（点击选中或钻取）</title>
            </g>
          </svg>
        </div>

        <!-- 选中节点快速操作条 -->
        <div v-if="selectedNode" class="lin-selected-bar">
          <a-space>
            <a-tag :style="{ backgroundColor: selectedNode.color, color: '#fff' }" size="small">
              {{ selectedNode.badge }}
            </a-tag>
            <span class="lin-mono" style="font-weight: 600">{{ selectedNode.id }}</span>
          </a-space>
          <a-space size="small">
            <a-button size="mini" type="primary" @click="drillToNode(selectedNode.id)">
              以此节点为中心钻取
            </a-button>
            <a-button size="mini" @click="emit('navigate', 'assets')">
              前往资产目录
            </a-button>
          </a-space>
        </div>
      </div>

      <div v-else class="lin-empty">
        暂无血缘关系记录，可点击右上角「SQL 解析注册血缘」或切换其它资产表/字段查询。
      </div>

      <!-- 血缘边明细表 -->
      <div class="lin-edges-header">
        <div class="dmp-section-title" style="margin: 0">血缘边明细（{{ mergedGraph.edges.length }} 条）</div>
        <a-input
          v-model="edgeKeyword"
          size="small"
          allow-clear
          style="width: 240px"
          placeholder="筛选上游 / 下游节点、表达式或任务名"
        />
      </div>

      <a-table
        :data="filteredEdges"
        :pagination="{ pageSize: 8 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="层级" data-index="lineage_level" :width="92">
            <template #cell="{ record }">
              <a-tag size="small" :color="record.lineage_level === 'COLUMN' ? 'purple' : record.lineage_level === 'METRIC' ? 'orange' : 'arcoblue'">
                {{ record.lineage_level || 'TABLE' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="上游节点" :width="230" ellipsis tooltip>
            <template #cell="{ record }">
              <a-link class="lin-mono" @click="drillToNode(record.upstream_id)">{{ record.upstream_id }}</a-link>
            </template>
          </a-table-column>
          <a-table-column title="下游节点" :width="230" ellipsis tooltip>
            <template #cell="{ record }">
              <a-link class="lin-mono" @click="drillToNode(record.downstream_id)">{{ record.downstream_id }}</a-link>
            </template>
          </a-table-column>
          <a-table-column title="转换表达式 (transform_sql)" ellipsis tooltip>
            <template #cell="{ record }">
              <code v-if="record.transform_sql" class="lin-mono" style="color: var(--dmp-text-secondary)">
                {{ record.transform_sql }}
              </code>
              <span v-else style="opacity: 0.4">-</span>
            </template>
          </a-table-column>
          <a-table-column title="来源加工任务" data-index="source_job" :width="175" ellipsis tooltip />
        </template>
      </a-table>
    </div>

    <!-- SQL 血缘解析与注册弹窗 -->
    <a-modal
      v-model:visible="registerModalVisible"
      title="SQL 血缘自动解析与注册（自动提取表级 + 字段级血缘）"
      :width="640"
      :ok-loading="registering"
      ok-text="解析并注册血缘"
      @ok="submitRegister"
    >
      <a-form :model="registerForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="目标下游表 (schema.table)" required>
              <a-select v-model="registerForm.targetTable" allow-create allow-search placeholder="选择或输入目标表">
                <a-option v-for="t in tableOptions" :key="t.fullName" :value="t.fullName">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="来源作业标识">
              <a-input v-model="registerForm.sourceJob" placeholder="如 etl_trade_daily" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="加工 SQL（自动解析 FROM / JOIN 上游表与 SELECT 字段映射）" required>
          <a-textarea
            v-model="registerForm.sql"
            :auto-size="{ minRows: 4, maxRows: 8 }"
            placeholder="SELECT o.order_id, s.store_name FROM dwd.dwd_trade_order_detail o JOIN dim.dim_store s ON o.store_id = s.store_id"
          />
        </a-form-item>

        <div class="lin-parse-preview">
          <a-button size="mini" type="outline" :loading="parsing" @click="previewParse">
            试解析上游表
          </a-button>
          <a-space v-if="parsedUpstreams.length" size="mini" wrap style="margin-left: 10px">
            <span class="lin-kpi-sub">识别到上游：</span>
            <a-tag v-for="u in parsedUpstreams" :key="u" color="green" size="small">{{ u }}</a-tag>
          </a-space>
        </div>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const props = defineProps<{ initialNode?: string }>();
const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

const loading = ref(false);
const zoom = ref(1);
const hoveredNodeId = ref('');
const selectedNode = ref<{ id: string; badge: string; color: string } | null>(null);
const edgeKeyword = ref('');

const tableOptions = ref<Array<{ id: number; layer: string; fullName: string }>>([]);
const columnOptions = ref<Array<{ columnId: string; tableName: string; columnName: string; layer: string; upstreamCount: number; downstreamCount: number }>>([]);
const metricOptions = ref<Array<{ metric_code: string; metric_name: string }>>([]);

const queryForm = reactive({
  mode: 'TABLE' as 'TABLE' | 'COLUMN' | 'METRIC',
  nodeId: 'dwd.dwd_trade_order_detail',
  columnId: 'dwd.dwd_trade_order_detail.pay_amt',
  metricCode: '',
  direction: 'BOTH' as 'BOTH' | 'UPSTREAM' | 'DOWNSTREAM',
  depth: 3,
});

const mergedGraph = ref<{ nodes: string[]; edges: any[] }>({ nodes: [], edges: [] });
const columnImpact = ref<any>(null);

const registerModalVisible = ref(false);
const registering = ref(false);
const parsing = ref(false);
const parsedUpstreams = ref<string[]>([]);
const registerForm = reactive({
  targetTable: 'dws.dws_trade_daily',
  sourceJob: 'manual_sql_lineage',
  sql: 'SELECT o.pay_date AS pay_date, o.store_id AS store_id, SUM(o.pay_amt) AS total_pay_amt FROM dwd.dwd_trade_order_detail o JOIN dim.dim_store s ON o.store_id = s.store_id GROUP BY o.pay_date, o.store_id',
});

const layerLegends = [
  { key: 'ODS', label: 'ODS 贴源', color: '#0fc6c2' },
  { key: 'DWD', label: 'DWD 明细', color: '#165dff' },
  { key: 'DIM', label: 'DIM 维表', color: '#00a870' },
  { key: 'DWS', label: 'DWS 汇总', color: '#722ed1' },
  { key: 'ADS', label: 'ADS 应用', color: '#00b42a' },
  { key: 'METRIC', label: 'METRIC 指标', color: '#ff7d00' },
];

const nodeWidth = computed(() => (queryForm.mode === 'COLUMN' ? 256 : 236));

const focusNodeId = computed(() => {
  if (queryForm.mode === 'METRIC') return `metric:${queryForm.metricCode}`;
  if (queryForm.mode === 'COLUMN') return queryForm.columnId;
  return queryForm.nodeId;
});

const modeLabel = computed(() => {
  if (queryForm.mode === 'METRIC') return '指标全链路溯源';
  const dirLabel =
    queryForm.direction === 'BOTH' ? '双向全景' : queryForm.direction === 'UPSTREAM' ? '上游溯源' : '下游影响';
  return queryForm.mode === 'COLUMN' ? `字段级 · ${dirLabel}` : `表级 · ${dirLabel}`;
});

function applyInitialNode(val?: string) {
  if (!val) return;
  if (val.startsWith('col:')) {
    queryForm.mode = 'COLUMN';
    queryForm.columnId = val.slice(4);
    queryForm.direction = 'BOTH';
  } else if (val.startsWith('metric:')) {
    queryForm.mode = 'METRIC';
    queryForm.metricCode = val.slice(7);
  } else {
    queryForm.mode = 'TABLE';
    queryForm.nodeId = val;
    queryForm.direction = 'BOTH';
  }
}

watch(
  () => props.initialNode,
  (val) => {
    if (val) {
      applyInitialNode(val);
      queryLineage();
    }
  }
);

function riskMeta(level?: string) {
  if (level === 'HIGH') return { label: '高风险 · 波及指标/质量门禁', color: 'red' };
  if (level === 'MEDIUM') return { label: '中风险 · 存在下游字段依赖', color: 'orange' };
  return { label: '低风险 · 暂无下游依赖', color: 'green' };
}

function badgeAndColor(nodeId: string) {
  const lower = nodeId.toLowerCase();
  const isCol = !lower.startsWith('metric:') && nodeId.split('.').length >= 3;
  const suffix = isCol ? ' 字段' : '';
  if (lower.startsWith('metric:')) return { layer: 'METRIC', badge: 'METRIC 指标', color: '#ff7d00' };
  if (lower.startsWith('ods.') || lower.includes('_ods')) return { layer: 'ODS', badge: `ODS${suffix || ' 贴源'}`, color: '#0fc6c2' };
  if (lower.startsWith('dwd.') || lower.includes('_dwd')) return { layer: 'DWD', badge: `DWD${suffix || ' 明细'}`, color: '#165dff' };
  if (lower.startsWith('dim.') || lower.includes('_dim')) return { layer: 'DIM', badge: `DIM${suffix || ' 维表'}`, color: '#00a870' };
  if (lower.startsWith('dws.') || lower.includes('_dws')) return { layer: 'DWS', badge: `DWS${suffix || ' 汇总'}`, color: '#722ed1' };
  if (lower.startsWith('ads.') || lower.includes('_ads')) return { layer: 'ADS', badge: `ADS${suffix || ' 应用'}`, color: '#00b42a' };
  return { layer: 'OTHER', badge: isCol ? 'COLUMN 字段' : 'NODE 资产', color: '#64748b' };
}

function splitColNode(nodeId: string) {
  if (nodeId.startsWith('metric:')) return { tablePart: '', colName: '' };
  const parts = nodeId.split('.');
  if (parts.length >= 3) {
    return { tablePart: parts.slice(0, -1).join('.'), colName: parts[parts.length - 1] };
  }
  return { tablePart: '', colName: '' };
}

function truncate(s: string, max: number) {
  return s.length > max ? s.slice(0, max - 1) + '…' : s;
}

const dagLayout = computed(() => {
  const rawNodes: string[] = mergedGraph.value.nodes || [];
  const rawEdges: any[] = mergedGraph.value.edges || [];
  if (!rawNodes.length) return { nodes: [], edges: [], width: 680, height: 180 };

  const indeg = new Map<string, number>();
  const adj = new Map<string, string[]>();
  rawNodes.forEach((id) => {
    indeg.set(id, 0);
    adj.set(id, []);
  });
  rawEdges.forEach((e) => {
    if (indeg.has(e.upstream_id) && indeg.has(e.downstream_id)) {
      adj.get(e.upstream_id)!.push(e.downstream_id);
      indeg.set(e.downstream_id, (indeg.get(e.downstream_id) || 0) + 1);
    }
  });

  const layers: string[][] = [];
  const rem = new Set(rawNodes);
  while (rem.size > 0) {
    const ready = Array.from(rem).filter((id) => (indeg.get(id) || 0) === 0);
    if (!ready.length) {
      layers.push(Array.from(rem));
      break;
    }
    layers.push(ready);
    ready.forEach((id) => {
      rem.delete(id);
      (adj.get(id) || []).forEach((nxt) => indeg.set(nxt, (indeg.get(nxt) || 1) - 1));
    });
  }

  const nw = nodeWidth.value;
  const colStep = nw + 66;
  const posMap = new Map<string, { x: number; y: number }>();
  const positioned: Array<{ id: string; x: number; y: number; layer: string; badge: string; color: string; tablePart: string; colName: string }> = [];
  let maxRows = 1;
  layers.forEach((col, cIdx) => {
    maxRows = Math.max(maxRows, col.length);
    col.forEach((id, rIdx) => {
      const x = 24 + cIdx * colStep;
      const y = 24 + rIdx * 84;
      posMap.set(id, { x, y });
      positioned.push({ id, x, y, ...badgeAndColor(id), ...splitColNode(id) });
    });
  });

  const edges = rawEdges
    .map((e) => {
      const a = posMap.get(e.upstream_id);
      const b = posMap.get(e.downstream_id);
      if (!a || !b) return null;
      const x1 = a.x + nw;
      const y1 = a.y + 30;
      const x2 = b.x;
      const y2 = b.y + 30;
      const dx = Math.max(38, Math.abs(x2 - x1) * 0.45);
      return {
        upstream_id: e.upstream_id,
        downstream_id: e.downstream_id,
        path: `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`,
      };
    })
    .filter(Boolean) as Array<{ upstream_id: string; downstream_id: string; path: string }>;

  return {
    nodes: positioned,
    edges,
    width: Math.max(680, layers.length * colStep + 40),
    height: Math.max(164, maxRows * 84 + 36),
  };
});

const touchedLayers = computed(() => {
  const s = new Set(dagLayout.value.nodes.map((n) => n.layer));
  return Array.from(s);
});

const upstreamCount = computed(() => {
  if (queryForm.mode === 'COLUMN' && columnImpact.value) {
    return Number(columnImpact.value.upstreamCount || 0);
  }
  const set = new Set<string>();
  mergedGraph.value.edges.forEach((e) => {
    if (e.downstream_id === focusNodeId.value) set.add(e.upstream_id);
  });
  return set.size;
});

const downstreamCount = computed(() => {
  if (queryForm.mode === 'COLUMN' && columnImpact.value) {
    return Number(columnImpact.value.downstreamCount || 0);
  }
  const set = new Set<string>();
  mergedGraph.value.edges.forEach((e) => {
    if (e.upstream_id === focusNodeId.value) set.add(e.downstream_id);
  });
  return set.size;
});

const filteredEdges = computed(() => {
  const kw = edgeKeyword.value.trim().toLowerCase();
  if (!kw) return mergedGraph.value.edges;
  return mergedGraph.value.edges.filter(
    (e) =>
      String(e.upstream_id || '').toLowerCase().includes(kw) ||
      String(e.downstream_id || '').toLowerCase().includes(kw) ||
      String(e.transform_sql || '').toLowerCase().includes(kw) ||
      String(e.source_job || '').toLowerCase().includes(kw)
  );
});

function isEdgeHighlighted(e: { upstream_id: string; downstream_id: string }) {
  if (!hoveredNodeId.value) return false;
  return e.upstream_id === hoveredNodeId.value || e.downstream_id === hoveredNodeId.value;
}

function isNodeRelated(nodeId: string) {
  if (!hoveredNodeId.value || nodeId === hoveredNodeId.value) return true;
  return mergedGraph.value.edges.some(
    (e) =>
      (e.upstream_id === hoveredNodeId.value && e.downstream_id === nodeId) ||
      (e.downstream_id === hoveredNodeId.value && e.upstream_id === nodeId)
  );
}

function selectNode(n: { id: string; badge: string; color: string }) {
  selectedNode.value = { id: n.id, badge: n.badge, color: n.color };
}

function drillToNode(nodeId: string) {
  if (nodeId.startsWith('metric:')) {
    queryForm.mode = 'METRIC';
    queryForm.metricCode = nodeId.slice(7);
  } else if (queryForm.mode === 'COLUMN' || nodeId.split('.').length >= 3) {
    queryForm.mode = 'COLUMN';
    queryForm.columnId = nodeId;
  } else {
    queryForm.mode = 'TABLE';
    queryForm.nodeId = nodeId;
  }
  selectedNode.value = null;
  queryLineage();
}

function drillToTable(tableFullName: string) {
  queryForm.mode = 'TABLE';
  queryForm.nodeId = tableFullName;
  queryForm.direction = 'BOTH';
  selectedNode.value = null;
  queryLineage();
}

function drillToMetric(metricCode: string) {
  queryForm.mode = 'METRIC';
  queryForm.metricCode = metricCode;
  selectedNode.value = null;
  queryLineage();
}

function onModeChange() {
  selectedNode.value = null;
  if (queryForm.mode === 'METRIC' && !queryForm.metricCode && metricOptions.value.length) {
    queryForm.metricCode = metricOptions.value[0].metric_code;
  } else if (queryForm.mode === 'COLUMN' && !queryForm.columnId && columnOptions.value.length) {
    queryForm.columnId = columnOptions.value[0].columnId;
  }
  queryLineage();
}

function dedupeGraph(graphs: Array<{ nodes?: string[]; edges?: any[] }>) {
  const nodeSet = new Set<string>();
  const edgeMap = new Map<string, any>();
  graphs.forEach((g) => {
    (g?.nodes || []).forEach((n) => nodeSet.add(n));
    (g?.edges || []).forEach((e) => {
      const key = `${e.upstream_id}->${e.downstream_id}::${e.lineage_level || ''}`;
      if (!edgeMap.has(key)) edgeMap.set(key, e);
    });
  });
  return { nodes: Array.from(nodeSet), edges: Array.from(edgeMap.values()) };
}

async function queryLineage() {
  loading.value = true;
  if (queryForm.mode !== 'COLUMN') {
    columnImpact.value = null;
  }
  try {
    if (queryForm.mode === 'METRIC') {
      if (!queryForm.metricCode) {
        mergedGraph.value = { nodes: [], edges: [] };
        return;
      }
      const res: any = await dmpApi.getMetricLineage(queryForm.metricCode, queryForm.depth);
      const base = res?.upstreamGraph || { nodes: [], edges: [] };
      const metricNode = `metric:${res?.metricCode || queryForm.metricCode}`;
      const nodes = [...(base.nodes || []), metricNode];
      const edges = [...(base.edges || [])];
      if (res?.primaryTable) {
        if (!nodes.includes(res.primaryTable)) nodes.push(res.primaryTable);
        edges.push({
          lineage_level: 'METRIC',
          upstream_id: res.primaryTable,
          downstream_id: metricNode,
          source_job: `semantic_model:${res.modelCode || ''}`,
          transform_sql: res.metricName || metricNode,
        });
      }
      mergedGraph.value = dedupeGraph([{ nodes, edges }]);
    } else if (queryForm.mode === 'COLUMN') {
      if (!queryForm.columnId.trim()) {
        columnImpact.value = null;
        mergedGraph.value = { nodes: [], edges: [] };
        return;
      }
      const res = await dmpApi.analyzeColumnImpact(queryForm.columnId.trim(), queryForm.direction, queryForm.depth);
      columnImpact.value = res;
      mergedGraph.value = dedupeGraph([{ nodes: res.nodes || [], edges: res.edges || [] }]);
    } else if (queryForm.direction === 'BOTH') {
      const [up, down] = await Promise.all([
        dmpApi.traceImpact(queryForm.nodeId, 'UPSTREAM', queryForm.depth),
        dmpApi.traceImpact(queryForm.nodeId, 'DOWNSTREAM', queryForm.depth),
      ]);
      mergedGraph.value = dedupeGraph([up, down]);
    } else {
      const res: any = await dmpApi.traceImpact(queryForm.nodeId, queryForm.direction, queryForm.depth);
      mergedGraph.value = dedupeGraph([res]);
    }
  } catch (e: any) {
    Message.error(e.message || '血缘查询失败');
  } finally {
    loading.value = false;
  }
}

function openRegisterModal() {
  parsedUpstreams.value = [];
  registerModalVisible.value = true;
}

async function previewParse() {
  if (!registerForm.sql.trim()) return;
  parsing.value = true;
  try {
    const res = await dmpApi.parseLineageSql(registerForm.sql);
    parsedUpstreams.value = res.upstreamTables || [];
    if (!parsedUpstreams.value.length) {
      Message.warning('未从 SQL 中识别到上游表');
    }
  } catch (e: any) {
    Message.error(e.message || 'SQL 解析失败');
  } finally {
    parsing.value = false;
  }
}

async function submitRegister() {
  if (!registerForm.targetTable.trim() || !registerForm.sql.trim()) {
    Message.warning('请填写目标表和加工 SQL');
    return;
  }
  registering.value = true;
  try {
    const res: any = await dmpApi.registerLineage({
      sql: registerForm.sql,
      targetTable: registerForm.targetTable,
      sourceJob: registerForm.sourceJob || 'manual_sql_lineage',
    });
    const tCnt = res?.tableEdges?.length ?? 0;
    const cCnt = res?.columnEdges?.length ?? 0;
    Message.success(`SQL 血缘注册成功：${tCnt} 条表级边、${cCnt} 条字段级边`);
    registerModalVisible.value = false;
    await loadOptions();
    queryForm.mode = 'TABLE';
    queryForm.nodeId = registerForm.targetTable;
    await queryLineage();
  } catch (e: any) {
    Message.error(e.message || '注册血缘失败');
  } finally {
    registering.value = false;
  }
}

async function loadOptions() {
  try {
    const [tblRes, metricRes, colRes] = await Promise.all([
      dmpApi.listTables(),
      dmpApi.listMetrics(),
      dmpApi.listLineageColumns(),
    ]);
    tableOptions.value = (tblRes.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
    metricOptions.value = metricRes.items || [];
    columnOptions.value = colRes.items || [];
    if (!queryForm.columnId && columnOptions.value.length) {
      queryForm.columnId = columnOptions.value[0].columnId;
    }
  } catch {
    // ignore
  }
}

onMounted(async () => {
  applyInitialNode(props.initialNode);
  await loadOptions();
  await queryLineage();
});
</script>

<style scoped>
.lin-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.lin-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.lin-kpi-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.lin-kpi-val {
  font-size: 22px;
  font-weight: 700;
  margin: 4px 0 2px;
  color: var(--dmp-text);
}
.lin-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.is-blue { color: #165dff; }
.is-cyan { color: #0fc6c2; }
.is-purple { color: #722ed1; }

.lin-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.lin-impact-panel {
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 12px;
}
.lin-impact-head {
  margin-bottom: 10px;
}
.lin-impact-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.lin-impact-box {
  padding: 9px 11px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.lin-impact-title {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 6px;
}
.lin-impact-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.lin-legend-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  border-radius: 8px 8px 0 0;
  border: 1px solid var(--dmp-border);
  border-bottom: none;
  background: var(--dmp-bg);
}
.lin-legend-items {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.lin-legend-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.lin-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.lin-zoom-text {
  font-size: 12px;
  min-width: 40px;
  text-align: center;
  color: var(--dmp-text-secondary);
}
.lin-dag-wrap {
  border: 1px solid var(--dmp-border);
  border-radius: 0 0 10px 10px;
  background: var(--dmp-bg);
  overflow: hidden;
}
.lin-svg-scroll {
  overflow-x: auto;
  padding: 6px;
}
.lin-node-g {
  cursor: pointer;
  transition: opacity 0.15s ease;
}
.lin-node-g:hover rect:first-child {
  filter: drop-shadow(0 4px 10px rgba(22, 93, 255, 0.2));
}
.lin-selected-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 14px;
  border-top: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.lin-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.lin-empty {
  padding: 40px 0;
  text-align: center;
  border: 1px solid var(--dmp-border);
  border-radius: 0 0 10px 10px;
  color: var(--dmp-text-secondary);
  font-size: 13px;
}
.lin-edges-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 16px 0 10px;
}
.lin-parse-preview {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
}
</style>
