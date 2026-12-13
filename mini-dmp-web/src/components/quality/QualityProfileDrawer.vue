<template>
  <a-drawer
    :visible="visible"
    title="表级数据剖析（Profiling）与智能规则推荐"
    :width="880"
    :footer="false"
    @cancel="emit('update:visible', false)"
  >
    <div class="qp-toolbar">
      <a-space wrap size="small">
        <a-select
          v-model="selectedTableId"
          size="small"
          style="width: 260px"
          allow-search
          placeholder="选择要剖析的资产表"
          @change="loadCachedProfile"
        >
          <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
            [{{ t.layer }}] {{ t.fullName }}
          </a-option>
        </a-select>
        <a-input
          v-model="partitionExpr"
          size="small"
          style="width: 190px"
          placeholder="可选分区过滤，如 dt='${biz_date}'"
        />
        <a-button
          type="primary"
          size="small"
          :loading="profiling"
          :disabled="!selectedTableId"
          @click="runProfiling"
        >
          开始实时数据剖析
        </a-button>
      </a-space>
    </div>

    <div v-if="profileData" class="qp-summary">
      <a-space wrap size="large">
        <span>目标表：<code class="qp-mono">{{ profileData.fullTable }}</code></span>
        <span>总行数：<b>{{ profileData.rowCount }}</b></span>
        <span>剖析列数：<b>{{ profileData.columnCount }}</b></span>
        <span>执行引擎：<a-tag size="small" color="arcoblue">{{ profileData.engineType }}</a-tag></span>
        <span>剖析时间：{{ profileData.profiledAt }}</span>
      </a-space>
    </div>

    <a-tabs v-if="profileData" v-model:active-key="activeTab" size="small" style="margin-top: 12px">
      <a-tab-pane key="recommend" :title="`智能推荐规则 (${recommendations.length})`">
        <div class="qp-rec-bar">
          <span class="qp-muted">已勾选 {{ selectedRecCodes.length }} 条推荐规则（已存在的规则默认跳过勾选）</span>
          <a-space size="small">
            <a-button size="mini" @click="selectAllNew">全选未配置项</a-button>
            <a-button
              type="primary"
              size="mini"
              :loading="adopting"
              :disabled="!selectedRecCodes.length"
              @click="adoptSelected"
            >
              一键采纳所选规则 ({{ selectedRecCodes.length }})
            </a-button>
          </a-space>
        </div>

        <a-table
          :data="recommendations"
          row-key="ruleCode"
          :row-selection="rowSelection"
          v-model:selected-keys="selectedRecCodes"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
          :scroll="{ y: 420 }"
        >
          <template #columns>
            <a-table-column title="推荐规则编码" data-index="ruleCode" :width="190">
              <template #cell="{ record }">
                <div class="qp-mono" style="font-weight: 600">{{ record.ruleCode }}</div>
                <a-tag v-if="record.alreadyExists" size="small" color="gray">已配置</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="字段" data-index="columnName" :width="110">
              <template #cell="{ record }">
                <span class="qp-mono">{{ record.columnName || '整表' }}</span>
              </template>
            </a-table-column>
            <a-table-column title="维度 / 类型" :width="150">
              <template #cell="{ record }">
                <a-space size="mini">
                  <a-tag size="small" color="purple">{{ dimLabel(record.dimension) }}</a-tag>
                  <a-tag size="small" color="arcoblue">{{ record.ruleType }}</a-tag>
                </a-space>
              </template>
            </a-table-column>
            <a-table-column title="阈值模式 / 表达式" :width="150">
              <template #cell="{ record }">
                <a-tag size="small" :color="record.thresholdMode === 'STATIC' ? 'gray' : 'orangered'">
                  {{ modeLabel(record.thresholdMode) }}
                </a-tag>
                <code class="qp-mono" style="margin-left: 4px">{{ record.thresholdExpr }}</code>
              </template>
            </a-table-column>
            <a-table-column title="推荐依据" data-index="reason" :ellipsis="true" :tooltip="true" />
          </template>
        </a-table>
      </a-tab-pane>

      <a-tab-pane key="columns" :title="`列级数据画像 (${columns.length})`">
        <a-table
          :data="columns"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
          :scroll="{ y: 440 }"
        >
          <template #columns>
            <a-table-column title="列名 / 类型" :width="175">
              <template #cell="{ record }">
                <div class="qp-mono" style="font-weight: 600">
                  {{ record.columnName }}
                  <a-tag v-if="record.isPrimaryKey" size="small" color="gold">PK</a-tag>
                </div>
                <div class="qp-muted">{{ record.dataType }} ({{ record.columnKind }})</div>
              </template>
            </a-table-column>
            <a-table-column title="空值率" :width="110">
              <template #cell="{ record }">
                <span :style="{ color: (record.nullRate || 0) > 0 ? '#f53f3f' : '#00b42a', fontWeight: 600 }">
                  {{ record.nullRate ?? 0 }}%
                </span>
                <span class="qp-muted"> ({{ record.nullCount ?? 0 }})</span>
              </template>
            </a-table-column>
            <a-table-column title="基数 / 唯一度" :width="130">
              <template #cell="{ record }">
                <div>{{ record.distinctCount ?? 0 }}</div>
                <div class="qp-muted">{{ record.uniquenessRate ?? 0 }}%</div>
              </template>
            </a-table-column>
            <a-table-column title="分布特征（Min / Max / Avg / 枚举）">
              <template #cell="{ record }">
                <div v-if="record.profileError" style="color: #f53f3f">{{ record.profileError }}</div>
                <div v-else-if="record.columnKind === 'NUMERIC'" class="qp-mono">
                  min={{ record.minValue }}, max={{ record.maxValue }}, avg={{ record.avgValue }}
                  <a-tag v-if="(record.negativeCount || 0) > 0" size="small" color="red" style="margin-left: 4px">
                    负值 {{ record.negativeCount }}
                  </a-tag>
                </div>
                <div v-else-if="record.columnKind === 'TEMPORAL'" class="qp-mono">
                  {{ record.minValue }} ~ {{ record.maxValue }}
                </div>
                <div v-else>
                  <span class="qp-muted">长度 {{ record.minLength ?? 0 }}~{{ record.maxLength ?? 0 }}</span>
                  <div v-if="record.sampleEnums?.length" style="margin-top: 3px">
                    <a-tag v-for="ev in record.sampleEnums.slice(0, 6)" :key="ev" size="small" style="margin-right: 4px">
                      {{ ev }}
                    </a-tag>
                  </div>
                </div>
              </template>
            </a-table-column>
          </template>
        </a-table>
      </a-tab-pane>
    </a-tabs>

    <a-empty
      v-else
      style="margin-top: 60px"
      description="请选择资产表并点击「开始实时数据剖析」，自动计算列分布并生成 DAMA 6 维度推荐规则"
    />
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  tableOptions: Array<{ id: number; layer: string; fullName: string }>;
  defaultTableId?: number;
  bizDate?: string;
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
  (e: 'adopted'): void;
}>();

const selectedTableId = ref<number | undefined>(undefined);
const partitionExpr = ref('');
const profiling = ref(false);
const adopting = ref(false);
const activeTab = ref('recommend');
const profileData = ref<any>(null);
const selectedRecCodes = ref<string[]>([]);

const rowSelection = {
  type: 'checkbox' as const,
  showCheckedAll: true,
};

const columns = computed(() => profileData.value?.columns || []);
const recommendations = computed(() => profileData.value?.recommendations || []);

const DIM_LABELS: Record<string, string> = {
  COMPLETENESS: '完整性',
  UNIQUENESS: '唯一性',
  VALIDITY: '有效性',
  CONSISTENCY: '一致性',
  ACCURACY: '准确性',
  TIMELINESS: '及时性',
};

function dimLabel(d?: string) {
  return (d && DIM_LABELS[d]) || d || '准确性';
}

function modeLabel(m?: string) {
  if (m === 'FLUCTUATION') return '波动率';
  if (m === 'ZSCORE') return '3σ基线';
  return '静态';
}

function selectAllNew() {
  selectedRecCodes.value = recommendations.value
    .filter((r: any) => !r.alreadyExists)
    .map((r: any) => r.ruleCode);
}

async function loadCachedProfile() {
  if (!selectedTableId.value) return;
  try {
    const res = await dmpApi.getLatestDqcProfile(selectedTableId.value);
    if (res && res.exists) {
      profileData.value = res;
      selectAllNew();
    } else {
      profileData.value = null;
      selectedRecCodes.value = [];
    }
  } catch {
    profileData.value = null;
  }
}

async function runProfiling() {
  if (!selectedTableId.value) return;
  profiling.value = true;
  try {
    profileData.value = await dmpApi.profileDqcTable(selectedTableId.value, {
      bizDate: props.bizDate || undefined,
      partitionExpr: partitionExpr.value.trim() || undefined,
    });
    selectAllNew();
    Message.success(`已完成 ${profileData.value.fullTable} 剖析，生成 ${recommendations.value.length} 条推荐规则`);
  } catch (e: any) {
    Message.error(e.message || '数据剖析失败');
  } finally {
    profiling.value = false;
  }
}

async function adoptSelected() {
  if (!selectedTableId.value || !selectedRecCodes.value.length) return;
  const chosen = recommendations.value.filter((r: any) => selectedRecCodes.value.includes(r.ruleCode));
  adopting.value = true;
  try {
    const res = await dmpApi.adoptDqcRecommendations(selectedTableId.value, chosen);
    Message.success(`成功采纳 ${res.createdCount} 条规则${res.skippedCount ? `（跳过 ${res.skippedCount} 条重复）` : ''}`);
    emit('adopted');
    await runProfiling();
  } catch (e: any) {
    Message.error(e.message || '批量采纳失败');
  } finally {
    adopting.value = false;
  }
}

watch(
  () => props.visible,
  (open) => {
    if (!open) return;
    selectedTableId.value = props.defaultTableId || props.tableOptions[0]?.id;
    loadCachedProfile();
  }
);
</script>

<style scoped>
.qp-toolbar {
  margin-bottom: 12px;
}
.qp-summary {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
  font-size: 12px;
}
.qp-rec-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.qp-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.qp-muted {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
</style>
