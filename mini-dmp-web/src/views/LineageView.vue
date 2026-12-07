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
            v-if="queryForm.mode === 'TABLE'"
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
                width="232"
                height="58"
                rx="9"
                :fill="n.id === focusNodeId ? 'rgba(22,93,255,0.09)' : 'var(--dmp-surface)'"
                :stroke="n.id === focusNodeId || n.id === selectedNode?.id ? '#165dff' : n.color"
                :stroke-width="n.id === focusNodeId || n.id === selectedNode?.id ? 2.2 : 1.3"
              />
              <rect width="5" height="58" rx="3" :fill="n.color" />
              <text x="14" y="21" font-size="10.5" font-weight="700" :fill="n.color">{{ n.badge }}</text>
              <text
                v-if="n.id === focusNodeId"
                x="180"
                y="20"
                font-size="10"
                font-weight="600"
                fill="#165dff"
              >
                焦点节点
              </text>
              <text x="14" y="42" font-size="12" fill="var(--dmp-text)" font-family="ui-monospace, monospace">
                {{ truncate(n.id, 27) }}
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
        暂无血缘关系记录，可点击右上角「SQL 解析注册血缘」或切换其它资产表查询。
      </div>

      <!-- 血缘边明细表 -->
      <div class="lin-edges-header">
        <div class="dmp-section-title" style="margin: 0">血缘边明细（{{ mergedGraph.edges.length }} 条）</div>
        <a-input
          v-model="edgeKeyword"
          size="small"
          allow-clear
          style="width: 240px"
          placeholder="筛选上游 / 下游节点或任务名"
        />
      </div>

      <a-table
        :data="filteredEdges"
        :pagination="{ pageSize: 8 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="层级" data-index="lineage_level" :width="95">
            <template #cell="{ record }">
              <a-tag size="small" color="arcoblue">{{ record.lineage_level || 'TABLE' }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="上游节点">
            <template #cell="{ record }">
              <a-link class="lin-mono" @click="drillToNode(record.upstream_id)">{{ record.upstream_id }}</a-link>
            </template>
          </a-table-column>
          <a-table-column title="下游节点">
            <template #cell="{ record }">
              <a-link class="lin-mono" @click="drillToNode(record.downstream_id)">{{ record.downstream_id }}</a-link>
            </template>
          </a-table-column>
          <a-table-column title="来源加工任务" data-index="source_job" :width="200" />
        </template>
      </a-table>
    </div>

    <!-- SQL 血缘解析与注册弹窗 -->
    <a-modal
      v-model:visible="registerModalVisible"
      title="SQL 血缘自动解析与注册"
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

        <a-form-item label="加工 SQL（自动解析 FROM / JOIN 上游表）" required>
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
const metricOptions = ref<Array<{ metric_code: string; metric_name: string }>>([]);

const queryForm = reactive({
  mode: 'TABLE' as 'TABLE' | 'METRIC',
  nodeId: props.initialNode || 'dwd.dwd_trade_order_detail',
  metricCode: '',
  direction: 'BOTH' as 'BOTH' | 'UPSTREAM' | 'DOWNSTREAM',
  depth: 3,
});

const mergedGraph = ref<{ nodes: string[]; edges: any[] }>({ nodes: [], edges: [] });

const registerModalVisible = ref(false);
const registering = ref(false);
const parsing = ref(false);
const parsedUpstreams = ref<string[]>([]);
const registerForm = reactive({
  targetTable: 'dws.dws_trade_daily',
  sourceJob: 'manual_sql_lineage',
  sql: 'SELECT o.pay_date, o.store_id, SUM(o.pay_amt) FROM dwd.dwd_trade_order_detail o JOIN dim.dim_store s ON o.store_id = s.store_id GROUP BY 1, 2',
});

const layerLegends = [
  { key: 'ODS', label: 'ODS 贴源', color: '#0fc6c2' },
  { key: 'DWD', label: 'DWD 明细', color: '#165dff' },
  { key: 'DIM', label: 'DIM 维表', color: '#00a870' },
  { key: 'DWS', label: 'DWS 汇总', color: '#722ed1' },
  { key: 'ADS', label: 'ADS 应用', color: '#00b42a' },
  { key: 'METRIC', label: 'METRIC 指标', color: '#ff7d00' },
];

const focusNodeId = computed(() =>
  queryForm.mode === 'METRIC' ? `metric:${queryForm.metricCode}` : queryForm.nodeId
);

const modeLabel = computed(() => {
  if (queryForm.mode === 'METRIC') return '指标全链路溯源';
  if (queryForm.direction === 'BOTH') return '双向全景';
  return queryForm.direction === 'UPSTREAM' ? '上游溯源' : '下游影响';
});

watch(
  () => props.initialNode,
  (val) => {
    if (val) {
      queryForm.mode = 'TABLE';
      queryForm.nodeId = val;
      queryForm.direction = 'BOTH';
      queryLineage();
    }
  }
);

function badgeAndColor(nodeId: string) {
  const lower = nodeId.toLowerCase();
  if (lower.startsWith('metric:')) return { layer: 'METRIC', badge: 'METRIC 指标', color: '#ff7d00' };
  if (lower.startsWith('ods.') || lower.includes('_ods')) return { layer: 'ODS', badge: 'ODS 贴源', color: '#0fc6c2' };
  if (lower.startsWith('dwd.') || lower.includes('_dwd')) return { layer: 'DWD', badge: 'DWD 明细', color: '#165dff' };
  if (lower.startsWith('dim.') || lower.includes('_dim')) return { layer: 'DIM', badge: 'DIM 维表', color: '#00a870' };
  if (lower.startsWith('dws.') || lower.includes('_dws')) return { layer: 'DWS', badge: 'DWS 汇总', color: '#722ed1' };
  if (lower.startsWith('ads.') || lower.includes('_ads')) return { layer: 'ADS', badge: 'ADS 应用', color: '#00b42a' };
  return { layer: 'OTHER', badge: 'NODE 资产', color: '#64748b' };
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

  const posMap = new Map<string, { x: number; y: number }>();
  const positioned: Array<{ id: string; x: number; y: number; layer: string; badge: string; color: string }> = [];
  let maxRows = 1;
  layers.forEach((col, cIdx) => {
    maxRows = Math.max(maxRows, col.length);
    col.forEach((id, rIdx) => {
      const x = 24 + cIdx * 296;
      const y = 24 + rIdx * 82;
      posMap.set(id, { x, y });
      positioned.push({ id, x, y, ...badgeAndColor(id) });
    });
  });

  const edges = rawEdges
    .map((e) => {
      const a = posMap.get(e.upstream_id);
      const b = posMap.get(e.downstream_id);
      if (!a || !b) return null;
      const x1 = a.x + 232;
      const y1 = a.y + 29;
      const x2 = b.x;
      const y2 = b.y + 29;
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
    width: Math.max(680, layers.length * 296 + 40),
    height: Math.max(160, maxRows * 82 + 36),
  };
});

const touchedLayers = computed(() => {
  const s = new Set(dagLayout.value.nodes.map((n) => n.layer));
  return Array.from(s);
});

const upstreamCount = computed(() => {
  const set = new Set<string>();
  mergedGraph.value.edges.forEach((e) => {
    if (e.downstream_id === focusNodeId.value) set.add(e.upstream_id);
  });
  return set.size;
});

const downstreamCount = computed(() => {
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
  } else {
    queryForm.mode = 'TABLE';
    queryForm.nodeId = nodeId;
  }
  selectedNode.value = null;
  queryLineage();
}

function onModeChange() {
  selectedNode.value = null;
  if (queryForm.mode === 'METRIC' && !queryForm.metricCode && metricOptions.value.length) {
    queryForm.metricCode = metricOptions.value[0].metric_code;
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
  try {
    if (queryForm.mode === 'METRIC') {
      if (!queryForm.metricCode) {
        mergedGraph.value = { nodes: [], edges: [] };
        return;
      }
      const res: any = await dmpApi.getMetricLineage(queryForm.metricCode, queryForm.depth);
      mergedGraph.value = dedupeGraph([res]);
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
    await dmpApi.registerLineage({
      sql: registerForm.sql,
      targetTable: registerForm.targetTable,
      sourceJob: registerForm.sourceJob || 'manual_sql_lineage',
    });
    Message.success('SQL 血缘解析并注册成功');
    registerModalVisible.value = false;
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
    const [tblRes, metricRes] = await Promise.all([dmpApi.listTables(), dmpApi.listMetrics()]);
    tableOptions.value = (tblRes.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
    metricOptions.value = metricRes.items || [];
  } catch {
    // ignore
  }
}

onMounted(async () => {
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
