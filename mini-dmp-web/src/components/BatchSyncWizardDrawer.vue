<template>
  <a-drawer
    :visible="visible"
    title="整库批量同步向导"
    :width="940"
    :footer="false"
    @cancel="close"
  >
    <a-steps :current="step" size="small" style="margin-bottom: 18px" changeable @change="onStepChange">
      <a-step title="选库与勾表" />
      <a-step title="逐表映射微调" />
      <a-step title="引擎策略与生成" />
    </a-steps>

    <!-- 顶部实时概览条 -->
    <div class="batch-banner">
      <div>
        <div class="batch-banner-label">源数据源</div>
        <div class="batch-banner-val">{{ form.sourceDsCode || '未选择' }}（已选 {{ selectedTables.length }} / {{ allTables.length }} 张表）</div>
      </div>
      <div class="batch-banner-arrow">── 整库 {{ dirLabel(form.direction) }} ──▶</div>
      <div>
        <div class="batch-banner-label">目标数据源 · 批次组</div>
        <div class="batch-banner-val">{{ form.targetDsCode || '未选择' }} · {{ form.batchGroup || '自动生成' }}</div>
      </div>
    </div>

    <!-- Step 1: 选库、命名规则与批量勾表 -->
    <div v-show="step === 1">
      <a-form :model="form" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="任务方向" required>
              <a-select v-model="form.direction" @change="onDirectionChange">
                <a-option value="INGEST">入仓采集（外部库 → 中台）</a-option>
                <a-option value="SHARE">数据共享（中台 → 外部库）</a-option>
                <a-option value="TRANSFER">跨库直传（源库 → 目标库）</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="源数据源" required>
              <a-select v-model="form.sourceDsCode" @change="loadTables">
                <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">{{ ds.name }} ({{ ds.code }})</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="目标数据源" required>
              <a-select v-model="form.targetDsCode">
                <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">{{ ds.name }} ({{ ds.code }})</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="批次组编码（用于整组管理）">
              <a-input v-model="form.batchGroup" placeholder="如 batch_erp_ods" />
            </a-form-item>
          </a-col>
          <a-col :span="5">
            <a-form-item label="目标 Schema">
              <a-input v-model="form.targetSchema" placeholder="如 ods" />
            </a-form-item>
          </a-col>
          <a-col :span="5">
            <a-form-item label="目标表前缀">
              <a-input v-model="form.targetTablePrefix" placeholder="如 ods_" />
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="目标表后缀">
              <a-input v-model="form.targetTableSuffix" placeholder="可选" />
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="任务编码前缀">
              <a-input v-model="form.taskCodePrefix" placeholder="如 ingest_" />
            </a-form-item>
          </a-col>
        </a-row>
      </a-form>

      <!-- 表搜索与快捷全选栏 -->
      <div style="display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-bottom: 10px">
        <a-space>
          <a-input v-model="tableSearch" size="small" placeholder="搜索源表名..." allow-clear style="width: 220px" />
          <a-select v-model="schemaFilter" size="small" placeholder="全部 Schema" allow-clear style="width: 150px">
            <a-option v-for="sc in availableSchemas" :key="sc" :value="sc">{{ sc }}</a-option>
          </a-select>
          <a-button size="small" :loading="introspecting" @click="loadTables">重新嗅探</a-button>
        </a-space>
        <a-space>
          <a-button size="mini" @click="selectAllFiltered">全选当前 ({{ filteredTables.length }})</a-button>
          <a-button size="mini" @click="selectedKeys = []">清空已选</a-button>
          <a-tag color="arcoblue" bordered>已勾选 {{ selectedKeys.length }} 张</a-tag>
        </a-space>
      </div>

      <a-table
        v-model:selected-keys="selectedKeys"
        row-key="sourceTable"
        :row-selection="{ type: 'checkbox', showCheckedAll: true }"
        :data="filteredTables"
        :loading="introspecting"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="源表名" data-index="sourceTable" :width="220" ellipsis tooltip>
            <template #cell="{ record }">
              <span style="font-family: monospace; font-weight: 600">{{ record.sourceTable }}</span>
            </template>
          </a-table-column>
          <a-table-column title="列数" data-index="columnCount" :width="65" />
          <a-table-column title="智能推荐主键" :width="135">
            <template #cell="{ record }">
              <a-tag v-if="record.suggestedPk" size="small" color="green" bordered>{{ record.suggestedPk }}</a-tag>
              <span v-else style="opacity: 0.45">未识别</span>
            </template>
          </a-table-column>
          <a-table-column title="智能推荐增量列" :width="140">
            <template #cell="{ record }">
              <a-tag v-if="record.suggestedIncrementalCol" size="small" color="cyan" bordered>{{ record.suggestedIncrementalCol }}</a-tag>
              <span v-else style="opacity: 0.45">-</span>
            </template>
          </a-table-column>
          <a-table-column title="目标表实时预览" ellipsis tooltip>
            <template #cell="{ record }">
              <span style="font-family: monospace; font-size: 12px; color: var(--dmp-accent)">
                {{ previewTargetTable(record.tableName) }}
              </span>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- Step 2: 逐表映射微调 -->
    <div v-show="step === 2">
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; flex-wrap: wrap; gap: 8px">
        <a-space>
          <span style="font-size: 12.5px; color: var(--dmp-text-secondary)">统一写入模式：</span>
          <a-select v-model="form.syncMode" size="small" style="width: 210px">
            <a-option value="FULL">全量覆盖（FULL）</a-option>
            <a-option value="INCREMENTAL">增量追加（INCREMENTAL）</a-option>
            <a-option value="UPSERT">主键合并（UPSERT）</a-option>
          </a-select>
          <a-button size="small" @click="applySyncModeToAll">一键应用到已选表</a-button>
          <a-button
            v-if="upsertMissingPkCount > 0"
            size="small"
            status="warning"
            @click="fallbackMissingPkToFull"
          >
            {{ upsertMissingPkCount }} 张无主键表切为 FULL
          </a-button>
        </a-space>
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          支持按表单独覆盖目标表名、写入模式、主键与增量列
        </span>
      </div>

      <a-table
        :data="selectedTables"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="源表" :width="175" ellipsis tooltip>
            <template #cell="{ record }">
              <span style="font-family: monospace; font-size: 12px">{{ record.sourceTable }}</span>
            </template>
          </a-table-column>
          <a-table-column title="目标表名" :width="185">
            <template #cell="{ record }">
              <a-input v-model="getSpec(record).targetTable" size="mini" />
            </template>
          </a-table-column>
          <a-table-column title="模式" :width="125">
            <template #cell="{ record }">
              <a-select v-model="getSpec(record).syncMode" size="mini">
                <a-option value="FULL">FULL</a-option>
                <a-option value="INCREMENTAL">INCREMENTAL</a-option>
                <a-option value="UPSERT">UPSERT</a-option>
              </a-select>
            </template>
          </a-table-column>
          <a-table-column title="主键列（UPSERT）" :width="145">
            <template #cell="{ record }">
              <a-select
                v-model="getSpec(record).primaryKeyCol"
                size="mini"
                allow-clear
                allow-create
                allow-search
                placeholder="留空"
                :status="getSpec(record).syncMode === 'UPSERT' && !getSpec(record).primaryKeyCol ? 'warning' : undefined"
              >
                <a-option v-for="c in record.columns" :key="c" :value="c">{{ c }}</a-option>
              </a-select>
            </template>
          </a-table-column>
          <a-table-column title="增量水位线列" :width="145">
            <template #cell="{ record }">
              <a-select
                v-model="getSpec(record).incrementalCol"
                size="mini"
                allow-clear
                allow-create
                allow-search
                placeholder="留空"
              >
                <a-option v-for="c in record.columns" :key="c" :value="c">{{ c }}</a-option>
              </a-select>
            </template>
          </a-table-column>
          <a-table-column title="WHERE 过滤">
            <template #cell="{ record }">
              <a-input v-model="getSpec(record).whereClause" size="mini" placeholder="可选" />
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- Step 3: 统一引擎策略、容错与批量执行选项 -->
    <div v-show="step === 3">
      <a-form :model="form" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="执行引擎">
              <a-select v-model="form.engineMode">
                <a-option value="JDBC">通用 JDBC 分批（支持双向）</a-option>
                <a-option value="ATTACH">DuckDB ATTACH 直拉</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="每批提交行数（Batch Size）">
              <a-input-number v-model="form.batchSize" :min="100" :max="50000" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="单表并发通道数（Parallelism）">
              <a-input-number v-model="form.parallelism" :min="1" :max="16" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="限速（行/秒，0=不限）">
              <a-input-number v-model="form.maxRowsPerSec" :min="0" :step="5000" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="带宽上限（MB/秒，0=不限）">
              <a-input-number v-model="form.maxMbPerSec" :min="0" :step="5" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="源库全局最大并发分片（0=不限）">
              <a-input-number v-model="form.maxSourceConcurrency" :min="0" :max="64" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="脏数据容忍条数">
              <a-input-number v-model="form.maxDirtyRecords" :min="0" :step="10" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="脏数据比例阈值（%）">
              <a-input-number v-model="form.maxDirtyRatioPct" :min="0" :max="100" :step="1" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="FULL 影子表原子切换">
              <a-switch v-model="form.atomicSwap" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="UPSERT 下推策略">
              <a-select v-model="form.upsertStrategy">
                <a-option value="AUTO">原生方言下推</a-option>
                <a-option value="DELETE_INSERT">先删后插</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="水位回溯窗口（秒）">
              <a-input-number v-model="form.watermarkLookbackSec" :min="0" :step="60" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="源表加列演进">
              <a-select v-model="form.schemaEvolution">
                <a-option value="ADD_COLUMN">自动加列（推荐）</a-option>
                <a-option value="IGNORE">忽略新增列</a-option>
                <a-option value="STRICT">严格阻断</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="分片重试次数（0~5）">
              <a-input-number v-model="form.maxRetries" :min="0" :max="5" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="初始退避（ms）">
              <a-input-number v-model="form.retryBackoffMs" :min="0" :max="30000" :step="250" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="统一 Quartz 定时调度 Cron（留空则仅手动/批量触发）">
          <a-space direction="vertical" fill>
            <a-input v-model="form.cronExpression" placeholder="例如 0 0 2 * * ?" />
            <a-space wrap>
              <a-tag checkable @click="form.cronExpression = ''">仅手动</a-tag>
              <a-tag checkable @click="form.cronExpression = '0 0 * * * ?'">每小时</a-tag>
              <a-tag checkable @click="form.cronExpression = '0 0 2 * * ?'">每天 02:00</a-tag>
            </a-space>
          </a-space>
        </a-form-item>

        <a-row :gutter="16" style="margin-top: 8px">
          <a-col :span="12">
            <a-space direction="vertical">
              <a-checkbox v-model="form.autoLineage">同步后自动登记血缘（dmp_lineage_edge）</a-checkbox>
              <a-checkbox v-model="form.autoMetadata">同步后自动刷新目标数据源资产目录</a-checkbox>
              <a-checkbox v-model="form.autoDqc">同步后触发目标表 DQC 校验</a-checkbox>
            </a-space>
          </a-col>
          <a-col :span="12">
            <a-space direction="vertical">
              <a-checkbox v-model="form.overwriteExisting">同名任务已存在时覆盖更新（取消则跳过）</a-checkbox>
              <a-checkbox v-model="form.runImmediately">批量生成后立即并发执行全部任务</a-checkbox>
              <div v-if="form.runImmediately" style="display: flex; align-items: center; gap: 8px; padding-left: 22px">
                <span style="font-size: 12px; color: var(--dmp-text-secondary)">表级并发度：</span>
                <a-input-number v-model="form.concurrency" :min="1" :max="4" size="mini" style="width: 80px" />
              </div>
            </a-space>
          </a-col>
        </a-row>
      </a-form>

      <div class="batch-summary-box">
        即将为 <strong>{{ selectedTables.length }}</strong> 张源表批量生成同步任务（批次组：<code>{{ form.batchGroup || '自动生成' }}</code>），
        {{ form.runImmediately ? `并按 ${form.concurrency} 并发立即执行。` : '生成后可在任务列表一键按组运行。' }}
      </div>
    </div>

    <!-- 底部导航按钮 -->
    <div style="display: flex; justify-content: space-between; margin-top: 22px; padding-top: 14px; border-top: 1px solid var(--dmp-border)">
      <a-button :disabled="step <= 1" @click="step--">上一步</a-button>
      <a-space>
        <a-button @click="close">取消</a-button>
        <a-button v-if="step < 3" type="primary" @click="nextStep">下一步</a-button>
        <a-button v-else type="primary" :loading="submitting" @click="submitBatch">
          {{ form.runImmediately ? `生成并执行 (${selectedTables.length} 张表)` : `一键生成 ${selectedTables.length} 个任务` }}
        </a-button>
      </a-space>
    </div>
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const props = defineProps<{
  visible: boolean;
  datasources: any[];
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
  (e: 'completed', payload: any): void;
}>();

interface TableMeta {
  sourceTable: string;
  schemaName: string;
  tableName: string;
  tableType: string;
  columnCount: number;
  columns: string[];
  suggestedPk: string;
  suggestedIncrementalCol: string;
}

interface TableSpecState {
  targetTable: string;
  syncMode: string;
  primaryKeyCol: string;
  incrementalCol: string;
  whereClause: string;
}

const step = ref(1);
const introspecting = ref(false);
const submitting = ref(false);
const allTables = ref<TableMeta[]>([]);
const selectedKeys = ref<string[]>([]);
const tableSearch = ref('');
const schemaFilter = ref('');
const tableSpecs = reactive<Record<string, TableSpecState>>({});

const form = reactive({
  batchGroup: '',
  direction: 'INGEST',
  sourceDsCode: 'ds_local_duckdb',
  targetDsCode: 'ds_local_duckdb',
  targetSchema: 'ods',
  targetTablePrefix: 'ods_',
  targetTableSuffix: '',
  taskCodePrefix: 'ingest_',
  syncMode: 'UPSERT',
  engineMode: 'JDBC',
  batchSize: 2000,
  watermarkLookbackSec: 0,
  parallelism: 4,
  maxRowsPerSec: 0,
  maxMbPerSec: 0,
  maxSourceConcurrency: 0,
  maxDirtyRecords: 0,
  maxDirtyRatioPct: 0,
  atomicSwap: true,
  upsertStrategy: 'AUTO',
  schemaEvolution: 'ADD_COLUMN',
  maxRetries: 2,
  retryBackoffMs: 500,
  cronExpression: '',
  autoLineage: true,
  autoMetadata: true,
  autoDqc: false,
  overwriteExisting: true,
  runImmediately: false,
  concurrency: 2,
});

const availableSchemas = computed(() => {
  const set = new Set<string>();
  for (const t of allTables.value) {
    if (t.schemaName) set.add(t.schemaName);
  }
  return Array.from(set);
});

const filteredTables = computed(() => {
  const kw = tableSearch.value.trim().toLowerCase();
  return allTables.value.filter((t) => {
    if (schemaFilter.value && t.schemaName !== schemaFilter.value) return false;
    if (kw && !t.sourceTable.toLowerCase().includes(kw)) return false;
    return true;
  });
});

const selectedTables = computed(() => {
  const keySet = new Set(selectedKeys.value);
  return allTables.value.filter((t) => keySet.has(t.sourceTable));
});

const upsertMissingPkCount = computed(() =>
  selectedTables.value.filter((t) => {
    const sp = getSpec(t);
    return sp.syncMode === 'UPSERT' && !sp.primaryKeyCol;
  }).length
);

function dirLabel(d: string) {
  if (d === 'INGEST') return '入仓采集';
  if (d === 'SHARE') return '数据共享';
  return '跨库直传';
}

function previewTargetTable(bareTable: string) {
  const name = `${form.targetTablePrefix || ''}${bareTable}${form.targetTableSuffix || ''}`;
  return form.targetSchema ? `${form.targetSchema}.${name}` : name;
}

function getSpec(t: TableMeta): TableSpecState {
  if (!tableSpecs[t.sourceTable]) {
    tableSpecs[t.sourceTable] = {
      targetTable: previewTargetTable(t.tableName),
      syncMode: form.syncMode,
      primaryKeyCol: t.suggestedPk || '',
      incrementalCol: t.suggestedIncrementalCol || '',
      whereClause: '',
    };
  }
  return tableSpecs[t.sourceTable];
}

function syncNamingToSpecs() {
  for (const t of allTables.value) {
    if (tableSpecs[t.sourceTable]) {
      tableSpecs[t.sourceTable].targetTable = previewTargetTable(t.tableName);
    }
  }
}

watch(() => [form.targetSchema, form.targetTablePrefix, form.targetTableSuffix], syncNamingToSpecs);

watch(
  () => props.visible,
  async (val) => {
    if (val) {
      step.value = 1;
      selectedKeys.value = [];
      tableSearch.value = '';
      schemaFilter.value = '';
      if (!form.sourceDsCode && props.datasources.length > 0) {
        form.sourceDsCode = props.datasources[0].code;
      }
      if (!form.targetDsCode && props.datasources.length > 0) {
        form.targetDsCode = props.datasources[0].code;
      }
      form.batchGroup = `batch_${form.sourceDsCode}_${String(Date.now()).slice(-4)}`;
      await loadTables();
    }
  }
);

function onDirectionChange() {
  form.taskCodePrefix = `${form.direction.toLowerCase()}_`;
  if (form.direction === 'SHARE') {
    form.targetTablePrefix = 'share_';
  } else if (form.direction === 'INGEST') {
    form.targetTablePrefix = 'ods_';
  } else {
    form.targetTablePrefix = '';
  }
}

async function loadTables() {
  if (!form.sourceDsCode) return;
  introspecting.value = true;
  try {
    const res = await dmpApi.introspectTablesDetail(form.sourceDsCode);
    allTables.value = res.items || [];
    for (const k of Object.keys(tableSpecs)) {
      delete tableSpecs[k];
    }
    selectedKeys.value = [];
    form.batchGroup = `batch_${form.sourceDsCode}_${String(Date.now()).slice(-4)}`;
  } catch (e: any) {
    Message.error(`源库表嗅探失败：${e.message}`);
    allTables.value = [];
  } finally {
    introspecting.value = false;
  }
}

function selectAllFiltered() {
  const merged = new Set(selectedKeys.value);
  for (const t of filteredTables.value) merged.add(t.sourceTable);
  selectedKeys.value = Array.from(merged);
}

function applySyncModeToAll() {
  for (const t of selectedTables.value) {
    getSpec(t).syncMode = form.syncMode;
  }
  Message.success(`已将 ${selectedTables.value.length} 张表的写入模式设为 ${form.syncMode}`);
}

function fallbackMissingPkToFull() {
  let changed = 0;
  for (const t of selectedTables.value) {
    const sp = getSpec(t);
    if (sp.syncMode === 'UPSERT' && !sp.primaryKeyCol) {
      sp.syncMode = 'FULL';
      changed++;
    }
  }
  Message.info(`已将 ${changed} 张无主键表切换为 FULL 模式`);
}

function onStepChange(target: number) {
  if (target > 1 && selectedKeys.value.length === 0) {
    Message.warning('请先勾选至少一张源表');
    return;
  }
  if (target === 2) {
    selectedTables.value.forEach((t) => getSpec(t));
  }
  step.value = target;
}

function nextStep() {
  if (step.value === 1 && selectedKeys.value.length === 0) {
    Message.warning('请先勾选至少一张源表');
    return;
  }
  if (step.value === 1) {
    selectedTables.value.forEach((t) => getSpec(t));
  }
  step.value++;
}

function close() {
  emit('update:visible', false);
}

async function submitBatch() {
  if (selectedTables.value.length === 0) {
    Message.warning('请至少选择一张源表');
    return;
  }
  submitting.value = true;
  try {
    const payload = {
      batchGroup: form.batchGroup,
      direction: form.direction,
      sourceDsCode: form.sourceDsCode,
      targetDsCode: form.targetDsCode,
      targetSchema: form.targetSchema,
      targetTablePrefix: form.targetTablePrefix,
      targetTableSuffix: form.targetTableSuffix,
      taskCodePrefix: form.taskCodePrefix,
      syncMode: form.syncMode,
      engineMode: form.engineMode,
      batchSize: form.batchSize,
      watermarkLookbackSec: form.watermarkLookbackSec,
      parallelism: form.parallelism,
      maxRowsPerSec: form.maxRowsPerSec,
      maxBytesPerSec: (form.maxMbPerSec || 0) * 1024 * 1024,
      maxSourceConcurrency: form.maxSourceConcurrency,
      maxDirtyRecords: form.maxDirtyRecords,
      maxDirtyRatio: Number(((form.maxDirtyRatioPct || 0) / 100).toFixed(4)),
      atomicSwap: form.atomicSwap,
      upsertStrategy: form.upsertStrategy,
      schemaEvolution: form.schemaEvolution,
      maxRetries: form.maxRetries,
      retryBackoffMs: form.retryBackoffMs,
      cronExpression: form.cronExpression,
      autoLineage: form.autoLineage,
      autoMetadata: form.autoMetadata,
      autoDqc: form.autoDqc,
      overwriteExisting: form.overwriteExisting,
      runImmediately: form.runImmediately,
      concurrency: form.concurrency,
      tables: selectedTables.value.map((t) => {
        const sp = getSpec(t);
        return {
          sourceTable: t.sourceTable,
          targetTable: sp.targetTable,
          syncMode: sp.syncMode,
          primaryKeyCol: sp.primaryKeyCol || null,
          incrementalCol: sp.incrementalCol || null,
          whereClause: sp.whereClause || null,
        };
      }),
    };
    const res = await dmpApi.createBatchSyncTasks(payload);
    Message.success(
      `整库任务生成完成：新建 ${res.createdCount} 个，更新 ${res.updatedCount} 个${res.skippedCount > 0 ? `，跳过 ${res.skippedCount} 个` : ''}`
    );
    emit('update:visible', false);
    emit('completed', res);
  } catch (e: any) {
    Message.error(`整库批量生成失败：${e.message}`);
  } finally {
    submitting.value = false;
  }
}
</script>

<style scoped>
.batch-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 10px;
  background: var(--dmp-accent-soft);
  border: 1px dashed var(--dmp-accent);
  margin-bottom: 16px;
}
.batch-banner-label {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.batch-banner-val {
  font-size: 12.5px;
  font-weight: 600;
  margin-top: 2px;
}
.batch-banner-arrow {
  font-size: 12px;
  font-weight: 700;
  color: var(--dmp-accent);
  white-space: nowrap;
}
.batch-summary-box {
  margin-top: 16px;
  padding: 12px 14px;
  border-radius: 8px;
  background: rgba(22, 93, 255, 0.06);
  border: 1px solid rgba(22, 93, 255, 0.2);
  font-size: 12.5px;
}
</style>
