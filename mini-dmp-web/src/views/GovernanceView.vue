<template>
  <div class="dmp-card">
    <a-tabs v-model:active-key="activeTab" type="rounded">
      <a-tab-pane key="lineage" title="血缘影响分析（可视化 DAG）">
        <a-space direction="vertical" fill size="medium" style="margin-top: 8px">
          <a-form :model="lineageForm" layout="inline" size="small">
            <a-form-item label="目标节点">
              <a-select
                v-model="lineageForm.nodeId"
                style="width: 320px"
                allow-create
                allow-search
                placeholder="选择数据资产表或输入字段节点"
              >
                <a-option v-for="t in tableOptions" :key="t.fullName" :value="t.fullName">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
            </a-form-item>
            <a-form-item label="追踪方向">
              <a-radio-group v-model="lineageForm.direction" type="button" size="small" @change="queryImpact">
                <a-radio value="DOWNSTREAM">下游影响</a-radio>
                <a-radio value="UPSTREAM">上游溯源</a-radio>
              </a-radio-group>
            </a-form-item>
            <a-form-item>
              <a-button type="primary" size="small" :loading="lineageLoading" @click="queryImpact">查询血缘</a-button>
            </a-form-item>
          </a-form>

          <!-- 可视化交互式 SVG 血缘 DAG -->
          <div v-if="dagLayout.nodes.length" class="lineage-dag-wrap">
            <div class="lineage-dag-tip">
              共命中 <strong>{{ dagLayout.nodes.length }}</strong> 个节点 / <strong>{{ dagLayout.edges.length }}</strong> 条血缘边（点击任意节点继续钻取）
            </div>
            <div class="lineage-svg-scroll">
              <svg :width="dagLayout.width" :height="dagLayout.height">
                <defs>
                  <marker id="linArrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                    <path d="M 0 1 L 10 5 L 0 9 z" fill="#64748b" />
                  </marker>
                </defs>
                <path
                  v-for="(e, idx) in dagLayout.edges"
                  :key="idx"
                  :d="e.path"
                  fill="none"
                  stroke="#94a3b8"
                  stroke-width="1.8"
                  marker-end="url(#linArrow)"
                />
                <g
                  v-for="n in dagLayout.nodes"
                  :key="n.id"
                  :transform="`translate(${n.x}, ${n.y})`"
                  class="lineage-node-g"
                  @click="drillNode(n.id)"
                >
                  <rect
                    width="220"
                    height="52"
                    rx="8"
                    :fill="n.id === lineageForm.nodeId ? 'rgba(22,93,255,0.08)' : 'var(--dmp-surface)'"
                    :stroke="n.id === lineageForm.nodeId ? '#165dff' : n.color"
                    :stroke-width="n.id === lineageForm.nodeId ? 2 : 1.3"
                  />
                  <rect width="5" height="52" rx="3" :fill="n.color" />
                  <text x="14" y="20" font-size="10.5" font-weight="700" :fill="n.color">{{ n.badge }}</text>
                  <text x="14" y="38" font-size="11.5" fill="var(--dmp-text)" font-family="ui-monospace, monospace">
                    {{ truncate(n.id, 26) }}
                  </text>
                  <title>{{ n.id }}（点击钻取）</title>
                </g>
              </svg>
            </div>
          </div>

          <a-table
            v-if="impactGraph?.edges?.length"
            :data="impactGraph.edges"
            :pagination="{ pageSize: 8 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="层级" data-index="lineage_level" :width="95" />
              <a-table-column title="上游节点" data-index="upstream_id" />
              <a-table-column title="下游节点" data-index="downstream_id" />
              <a-table-column title="来源任务" data-index="source_job" :width="180" />
            </template>
          </a-table>
        </a-space>
      </a-tab-pane>

      <a-tab-pane key="dqc" title="DQC 质量规则与日志">
        <a-space direction="vertical" fill size="medium" style="margin-top: 8px">
          <div class="dmp-page-header" style="margin-bottom: 4px">
            <a-space>
              <a-select v-model="selectedDqcTableId" size="small" style="width: 260px" placeholder="选择待校验资产表">
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
                  [{{ t.layer }}] {{ t.fullName }} (ID={{ t.id }})
                </a-option>
              </a-select>
              <a-button type="primary" size="small" :loading="runningDqc" @click="runDqc(selectedDqcTableId)">
                立即执行质量校验
              </a-button>
              <a-button size="small" @click="loadDqc">刷新</a-button>
            </a-space>
            <a-button type="outline" size="small" @click="openNewRuleModal">
              <template #icon><icon-plus /></template>
              新增 DQC 规则
            </a-button>
          </div>

          <a-table :data="dqcRules" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="规则编码" data-index="rule_code" :width="180" />
              <a-table-column title="类型" data-index="rule_type" :width="130" />
              <a-table-column title="级别" data-index="severity" :width="85">
                <template #cell="{ record }">
                  <a-tag :color="record.severity === 'BLOCK' ? 'red' : 'orange'" bordered>{{ record.severity }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="目标表 ID" data-index="table_id" :width="95" />
              <a-table-column title="校验 SQL" data-index="check_expr" :ellipsis="true" :tooltip="true" />
            </template>
          </a-table>

          <div class="dmp-section-title" style="margin-top: 8px">最近执行记录</div>
          <a-table :data="dqcLogs" :pagination="{ pageSize: 8 }" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="规则" data-index="rule_code" />
              <a-table-column title="状态" data-index="status" :width="100">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'PASSED' ? 'green' : 'red'" bordered>{{ record.status }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="异常数" data-index="actual_value" :width="90" />
              <a-table-column title="耗时(ms)" data-index="executed_ms" :width="100" />
              <a-table-column title="执行时间" data-index="executed_at" :width="180" />
            </template>
          </a-table>
        </a-space>
      </a-tab-pane>

      <a-tab-pane key="reconcile" title="ODS 数据对账">
        <ReconcilePanel />
      </a-tab-pane>
    </a-tabs>

    <!-- 新增 DQC 规则弹窗 -->
    <a-modal v-model:visible="ruleModalVisible" title="新增 DQC 数据质量规则" :width="580" @ok="submitRule">
      <a-form :model="ruleForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="规则编码" required><a-input v-model="ruleForm.ruleCode" placeholder="如 dqc_order_non_neg" /></a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="目标数据表" required>
              <a-select v-model="ruleForm.tableId">
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">[{{ t.layer }}] {{ t.fullName }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="规则类型">
              <a-select v-model="ruleForm.ruleType">
                <a-option value="NOT_NULL">非空检查 (NOT_NULL)</a-option>
                <a-option value="UNIQUENESS">唯一性 (UNIQUENESS)</a-option>
                <a-option value="ROW_COUNT">行数下限 (ROW_COUNT)</a-option>
                <a-option value="CUSTOM_SQL">自定义 SQL</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="告警级别">
              <a-select v-model="ruleForm.severity">
                <a-option value="BLOCK">BLOCK（失败阻断下游）</a-option>
                <a-option value="WARN">WARN（仅告警放行）</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="期望阈值">
              <a-input v-model="ruleForm.thresholdExpr" placeholder="如 == 0 或 > 0" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="校验 SQL（返回单个数值用于阈值比对）" required>
          <a-textarea v-model="ruleForm.checkExpr" :auto-size="{ minRows: 3, maxRows: 5 }" placeholder="SELECT COUNT(*) FROM dwd.dwd_trade_order_detail WHERE pay_amt < 0" />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import ReconcilePanel from '../components/ReconcilePanel.vue';

const props = defineProps<{ initialNode?: string }>();

const activeTab = ref('lineage');
const lineageLoading = ref(false);
const runningDqc = ref(false);
const tableOptions = ref<Array<{ id: number; layer: string; fullName: string }>>([]);
const selectedDqcTableId = ref<number>(1);

const lineageForm = reactive({
  nodeId: props.initialNode || 'dwd.dwd_trade_order_detail',
  direction: 'DOWNSTREAM',
});
const impactGraph = ref<any>(null);
const dqcRules = ref<any[]>([]);
const dqcLogs = ref<any[]>([]);

const ruleModalVisible = ref(false);
const ruleForm = reactive({
  ruleCode: '',
  tableId: 1,
  ruleType: 'CUSTOM_SQL',
  severity: 'BLOCK',
  thresholdExpr: '== 0',
  checkExpr: '',
});

watch(
  () => props.initialNode,
  (val) => {
    if (val) {
      lineageForm.nodeId = val;
      activeTab.value = 'lineage';
      queryImpact();
    }
  }
);

function badgeAndColor(nodeId: string) {
  const lower = nodeId.toLowerCase();
  if (lower.startsWith('ods.') || lower.includes('_ods')) return { badge: 'ODS 贴源', color: '#0fc6c2' };
  if (lower.startsWith('dwd.') || lower.includes('_dwd')) return { badge: 'DWD 明细', color: '#165dff' };
  if (lower.startsWith('dim.') || lower.includes('_dim')) return { badge: 'DIM 维表', color: '#00a870' };
  if (lower.startsWith('dws.') || lower.includes('_dws')) return { badge: 'DWS 汇总', color: '#722ed1' };
  if (lower.startsWith('ads.') || lower.includes('_ads')) return { badge: 'ADS 应用', color: '#00b42a' };
  return { badge: 'NODE 资产', color: '#ff7d00' };
}

function truncate(s: string, max: number) {
  return s.length > max ? s.slice(0, max - 1) + '…' : s;
}

const dagLayout = computed(() => {
  const rawNodes: string[] = impactGraph.value?.nodes || [];
  const rawEdges: any[] = impactGraph.value?.edges || [];
  if (!rawNodes.length) return { nodes: [], edges: [], width: 600, height: 180 };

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
  const positioned: Array<{ id: string; x: number; y: number; badge: string; color: string }> = [];
  let maxRows = 1;
  layers.forEach((col, cIdx) => {
    maxRows = Math.max(maxRows, col.length);
    col.forEach((id, rIdx) => {
      const x = 24 + cIdx * 280;
      const y = 20 + rIdx * 76;
      posMap.set(id, { x, y });
      const meta = badgeAndColor(id);
      positioned.push({ id, x, y, ...meta });
    });
  });

  const edges = rawEdges
    .map((e) => {
      const a = posMap.get(e.upstream_id);
      const b = posMap.get(e.downstream_id);
      if (!a || !b) return null;
      const x1 = a.x + 220;
      const y1 = a.y + 26;
      const x2 = b.x;
      const y2 = b.y + 26;
      const dx = Math.max(36, Math.abs(x2 - x1) * 0.45);
      return { path: `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}` };
    })
    .filter(Boolean) as Array<{ path: string }>;

  return {
    nodes: positioned,
    edges,
    width: Math.max(640, layers.length * 280 + 40),
    height: Math.max(140, maxRows * 76 + 32),
  };
});

function drillNode(nodeId: string) {
  lineageForm.nodeId = nodeId;
  queryImpact();
}

async function loadTables() {
  try {
    const res = await dmpApi.listTables();
    tableOptions.value = (res.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
    if (tableOptions.value.length && !tableOptions.value.some((t) => t.id === selectedDqcTableId.value)) {
      selectedDqcTableId.value = tableOptions.value[0].id;
    }
  } catch {
    // ignore
  }
}

async function queryImpact() {
  lineageLoading.value = true;
  try {
    impactGraph.value = await dmpApi.traceImpact(lineageForm.nodeId, lineageForm.direction);
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    lineageLoading.value = false;
  }
}

async function loadDqc() {
  try {
    const [rules, logs] = await Promise.all([dmpApi.listDqcRules(), dmpApi.listDqcLogs()]);
    dqcRules.value = rules.items || [];
    dqcLogs.value = logs.items || [];
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function runDqc(tableId: number) {
  runningDqc.value = true;
  try {
    await dmpApi.runDqcForTable(tableId);
    Message.success('DQC 质量校验执行完成');
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message);
    await loadDqc();
  } finally {
    runningDqc.value = false;
  }
}

function openNewRuleModal() {
  Object.assign(ruleForm, {
    ruleCode: `dqc_rule_${Date.now() % 1000}`,
    tableId: selectedDqcTableId.value || 1,
    ruleType: 'CUSTOM_SQL',
    severity: 'BLOCK',
    thresholdExpr: '== 0',
    checkExpr: 'SELECT COUNT(*) FROM dwd.dwd_trade_order_detail WHERE pay_amt < 0',
  });
  ruleModalVisible.value = true;
}

async function submitRule() {
  try {
    await dmpApi.createDqcRule({ ...ruleForm });
    Message.success('DQC 规则已创建');
    ruleModalVisible.value = false;
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message);
  }
}

onMounted(() => {
  loadTables();
  queryImpact();
  loadDqc();
});
</script>

<style scoped>
.lineage-dag-wrap {
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  background: var(--dmp-bg);
  overflow: hidden;
}
.lineage-dag-tip {
  padding: 8px 14px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
  border-bottom: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.lineage-svg-scroll {
  overflow-x: auto;
  padding: 6px;
}
.lineage-node-g {
  cursor: pointer;
}
.lineage-node-g:hover rect:first-child {
  filter: drop-shadow(0 4px 10px rgba(22, 93, 255, 0.18));
}
</style>
