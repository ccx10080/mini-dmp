<template>
  <a-drawer
    :visible="visible"
    width="min(780px, 95vw)"
    :title="request ? `底层明细穿透 · ${request.title}` : '底层明细穿透'"
    :footer="false"
    unmount-on-close
    @cancel="emit('close')"
  >
    <div v-if="request" class="dt-drawer-wrap">
      <div class="dt-toolbar">
        <a-space size="mini" wrap>
          <a-tag size="small" color="arcoblue" bordered>模型：{{ request.modelCode }}</a-tag>
          <a-tag v-for="(tag, idx) in activeContextTags" :key="idx" size="small" color="purple" bordered>
            {{ tag }}
          </a-tag>
          <a-tag v-if="meta" size="small" color="green" bordered>
            {{ meta.rowCount }} 条 · {{ meta.durationMs }} ms
          </a-tag>
        </a-space>

        <a-space size="mini">
          <a-select v-model="limit" size="mini" style="width: 88px" @change="runDrillthrough">
            <a-option :value="50">前 50 行</a-option>
            <a-option :value="200">前 200 行</a-option>
            <a-option :value="500">前 500 行</a-option>
          </a-select>
          <a-button size="mini" @click="showSql = !showSql">{{ showSql ? '隐藏 SQL' : 'SQL' }}</a-button>
          <a-button size="mini" type="outline" :disabled="!rows.length" @click="exportCsv">导出 CSV</a-button>
          <a-button size="mini" :loading="loading" @click="runDrillthrough">刷新</a-button>
        </a-space>
      </div>

      <div v-if="showSql && meta?.compiledSql" class="dt-sql-box">
        {{ meta.compiledSql }}
      </div>

      <a-spin :loading="loading" style="width: 100%; flex: 1; min-height: 0">
        <a-table
          v-if="rows.length"
          :data="rows"
          :pagination="{ pageSize: 20, showTotal: true }"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
          :scroll="{ x: 'max-content', y: 520 }"
        >
          <template #columns>
            <a-table-column
              v-for="col in columns"
              :key="col"
              :title="FIELD_LABELS[col] || col"
              :data-index="col"
              :sortable="{ sortDirections: ['ascend', 'descend'] }"
            >
              <template #cell="{ record }">
                <span v-if="typeof record[col] === 'number'" style="font-variant-numeric: tabular-nums">
                  {{ formatNumber(record[col]) }}
                </span>
                <span v-else>{{ record[col] ?? '-' }}</span>
              </template>
            </a-table-column>
          </template>
        </a-table>
        <a-empty v-else-if="!loading" description="当前筛选口径下暂无底层明细记录" style="margin-top: 64px" />
      </a-spin>
    </div>
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../../api/client';
import { buildFilterTree, type AdhocFilterItem } from '../../../utils/dataAppsStore';
import type { DashboardBus } from '../core/useDashboardBus';
import type { DashboardDrillthroughRequest } from '../core/types';

const props = defineProps<{
  visible: boolean;
  request: DashboardDrillthroughRequest | null;
  bus: DashboardBus;
  viewerRole?: string;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
}>();

const FIELD_LABELS: Record<string, string> = {
  order_id: '订单号',
  user_id: '用户ID',
  region_name: '大区',
  channel: '渠道',
  pay_date: '支付日期',
  order_status: '订单状态',
  category_name: '品类',
  pay_amount: '支付金额',
  paid_order_cnt: '支付单数',
  refund_amount: '退款金额',
};

const loading = ref(false);
const limit = ref(200);
const showSql = ref(false);
const rows = ref<any[]>([]);
const meta = ref<{ rowCount: number; durationMs: number; compiledSql?: string } | null>(null);

const columns = computed(() => (rows.value.length ? Object.keys(rows.value[0]) : []));

const activeContextTags = computed(() => {
  const tags: string[] = [];
  const gf = props.bus.globalFilters;
  if (gf.startDate && gf.endDate) tags.push(`日期：${gf.startDate} ~ ${gf.endDate}`);
  else if (gf.datePreset) tags.push(`时间预设：${gf.datePreset}`);
  for (const [dim, vals] of Object.entries(gf.dims)) {
    if (vals?.length) tags.push(`${FIELD_LABELS[dim] || dim} ∈ [${vals.join(', ')}]`);
  }
  for (const cf of props.bus.crossFilters.value) {
    tags.push(`联动：${cf.dimLabel || FIELD_LABELS[cf.dim] || cf.dim} = ${cf.value}`);
  }
  for (const ep of props.request?.extraPredicates || []) {
    tags.push(`穿透：${ep.label || FIELD_LABELS[ep.dim] || ep.dim} = ${ep.value}`);
  }
  return tags;
});

function formatNumber(v: number): string {
  return Number.isInteger(v) ? v.toLocaleString('zh-CN') : v.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

async function runDrillthrough() {
  const req = props.request;
  if (!req?.modelCode) return;
  loading.value = true;
  rows.value = [];
  meta.value = null;
  try {
    const filters: AdhocFilterItem[] = [];
    const gf = props.bus.globalFilters;
    for (const [dim, vals] of Object.entries(gf.dims)) {
      if (vals?.length) {
        filters.push({ dim, op: 'IN', value: vals.join(','), values: vals });
      }
    }
    for (const cf of props.bus.crossFilters.value) {
      filters.push({ dim: cf.dim, op: 'EQ', value: cf.value, values: [cf.value] });
    }
    for (const ep of req.extraPredicates || []) {
      filters.push({ dim: ep.dim, op: 'EQ', value: ep.value, values: [ep.value] });
    }

    const startDate = gf.startDate && gf.endDate ? gf.startDate : gf.datePreset ? undefined : req.startDate;
    const endDate = gf.startDate && gf.endDate ? gf.endDate : gf.datePreset ? undefined : req.endDate;
    const dateRangePreset = gf.startDate && gf.endDate ? undefined : gf.datePreset || req.dateRangePreset;

    const role = props.viewerRole || 'admin';
    const res = await dmpApi.drillthroughMetrics(
      {
        modelCode: req.modelCode,
        startDate: startDate || undefined,
        endDate: endDate || undefined,
        dateRangePreset: dateRangePreset || undefined,
        filterTree: buildFilterTree(filters, 'AND'),
        limit: limit.value,
      },
      {
        'X-User-Id': `dash_${role}`,
        'X-User-Role': encodeURIComponent(role),
      }
    );
    rows.value = res.rows || [];
    meta.value = res.meta || null;
  } catch (e: any) {
    Message.error(e?.message || '底层明细穿透查询失败');
  } finally {
    loading.value = false;
  }
}

function exportCsv() {
  if (!rows.value.length) return;
  const cols = columns.value;
  const lines = [
    cols.join(','),
    ...rows.value.map((r) => cols.map((c) => `"${String(r[c] ?? '').replace(/"/g, '""')}"`).join(',')),
  ];
  const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${props.request?.modelCode || 'dashboard'}_drillthrough.csv`;
  a.click();
  URL.revokeObjectURL(url);
  Message.success('已导出穿透底层明细 CSV');
}

watch(
  () => [props.visible, props.request],
  () => {
    if (props.visible && props.request) {
      showSql.value = false;
      runDrillthrough();
    }
  },
  { immediate: true }
);
</script>

<style scoped>
.dt-drawer-wrap {
  display: flex;
  flex-direction: column;
  gap: 10px;
  height: 100%;
}
.dt-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}
.dt-sql-box {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11.5px;
  padding: 10px 12px;
  border-radius: 6px;
  background: #1d2129;
  color: #e5e6eb;
  max-height: 130px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
