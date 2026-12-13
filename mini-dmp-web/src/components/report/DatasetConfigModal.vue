<template>
  <a-modal
    :visible="visible"
    title="多数据集管理（支持同表多源分片与 datasetJoin 关联）"
    :width="820"
    :footer="false"
    @cancel="$emit('update:visible', false)"
  >
    <div class="dcm-body">
      <div class="dcm-sidebar">
        <div class="dcm-side-head">
          <span>数据集列表 ({{ datasets.length }})</span>
          <a-button size="mini" type="primary" @click="addDataset">
            <template #icon><icon-plus /></template>
            新增
          </a-button>
        </div>
        <div
          v-for="(ds, idx) in datasets"
          :key="ds.id + idx"
          :class="['dcm-ds-item', activeIdx === idx ? 'is-active' : '']"
          @click="activeIdx = idx"
        >
          <div class="dcm-ds-title">
            <a-tag size="small" :color="ds.provider === 'SEMANTIC' ? 'arcoblue' : 'purple'">
              {{ ds.provider }}
            </a-tag>
            <strong>{{ ds.id }}</strong>
          </div>
          <div class="dcm-ds-sub">{{ ds.name || '未命名数据集' }}</div>
          <a-button
            v-if="datasets.length > 1"
            class="dcm-ds-del"
            size="mini"
            type="text"
            status="danger"
            @click.stop="removeDataset(idx)"
          >
            删除
          </a-button>
        </div>
      </div>

      <div v-if="activeDs" class="dcm-editor">
        <a-form :model="activeDs" layout="vertical" size="small">
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="数据集 ID（绑定前缀）">
                <a-input v-model="activeDs.id" placeholder="如 ds1, ds2" @change="$emit('mutated')" />
              </a-form-item>
            </a-col>
            <a-col :span="10">
              <a-form-item label="显示名称">
                <a-input v-model="activeDs.name" placeholder="如 大区目标数据集" @change="$emit('mutated')" />
              </a-form-item>
            </a-col>
            <a-col :span="6">
              <a-form-item label="SPI 数据源引擎">
                <a-select v-model="activeDs.provider" @change="$emit('mutated')">
                  <a-option value="SEMANTIC">SEMANTIC (RLS)</a-option>
                  <a-option value="SQL">SQL (只读)</a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>

          <template v-if="activeDs.provider === 'SEMANTIC'">
            <a-row :gutter="12">
              <a-col :span="12">
                <a-form-item label="语义模型编码">
                  <a-input v-model="activeDs.modelCode" placeholder="如 sm_trade_order" @change="$emit('mutated')" />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item label="最大返回行数">
                  <a-input-number v-model="activeDs.maxRows" :min="100" :max="50000" @change="$emit('mutated')" />
                </a-form-item>
              </a-col>
            </a-row>
            <a-form-item label="维度字段（逗号分隔）">
              <a-input
                :model-value="(activeDs.dimensions || []).join(',')"
                placeholder="region_name,channel"
                @update:model-value="updateListField('dimensions', $event)"
              />
            </a-form-item>
            <a-form-item label="指标字段（逗号分隔）">
              <a-input
                :model-value="(activeDs.metrics || []).join(',')"
                placeholder="gmv,order_cnt"
                @update:model-value="updateListField('metrics', $event)"
              />
            </a-form-item>

            <div class="dcm-field-chips" v-if="allSemanticFields.length">
              <span class="dcm-chip-label">点击插入绑定到当前单元格：</span>
              <a-tag
                v-for="f in allSemanticFields"
                :key="f"
                size="small"
                color="arcoblue"
                style="cursor: pointer"
                @click="$emit('insert-binding', `\${${activeDs.id}.${f}}`)"
              >
                ${ {{ activeDs.id }}.{{ f }} }
              </a-tag>
            </div>
          </template>

          <template v-else>
            <a-row :gutter="12">
              <a-col :span="12">
                <a-form-item label="数据源编码">
                  <a-input v-model="activeDs.dsCode" placeholder="ds_local_duckdb" @change="$emit('mutated')" />
                </a-form-item>
              </a-col>
              <a-col :span="12">
                <a-form-item label="最大返回行数（防 OOM）">
                  <a-input-number v-model="activeDs.maxRows" :min="100" :max="50000" @change="$emit('mutated')" />
                </a-form-item>
              </a-col>
            </a-row>
            <a-form-item label="只读参数化 SQL（支持 :param_name 命名参数，自动拦截非 SELECT）">
              <a-textarea
                v-model="activeDs.sql"
                :auto-size="{ minRows: 5, maxRows: 10 }"
                placeholder="SELECT region_name, SUM(pay_amount) AS pay_amount FROM dws.dws_trade_order_1d GROUP BY 1"
                @change="$emit('mutated')"
              />
            </a-form-item>
          </template>
        </a-form>
      </div>
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import type { DatasetDef } from '../../types/reportSpec';

const props = defineProps<{
  visible: boolean;
  datasets: DatasetDef[];
}>();

const emit = defineEmits<{
  (e: 'update:visible', v: boolean): void;
  (e: 'mutated'): void;
  (e: 'insert-binding', expr: string): void;
}>();

const activeIdx = ref(0);

const activeDs = computed(() => props.datasets[activeIdx.value] || null);

const allSemanticFields = computed(() => {
  if (!activeDs.value) return [];
  return [...(activeDs.value.dimensions || []), ...(activeDs.value.metrics || [])];
});

watch(
  () => props.visible,
  (v) => {
    if (v && activeIdx.value >= props.datasets.length) {
      activeIdx.value = 0;
    }
  }
);

function addDataset() {
  const nextNum = props.datasets.length + 1;
  props.datasets.push({
    id: `ds${nextNum}`,
    name: `附加数据集 ${nextNum}`,
    provider: 'SQL',
    dsCode: 'ds_local_duckdb',
    sql: 'SELECT channel, SUM(pay_amount) AS amount FROM dws.dws_trade_order_1d GROUP BY 1',
    maxRows: 50000,
  });
  activeIdx.value = props.datasets.length - 1;
  emit('mutated');
}

function removeDataset(idx: number) {
  props.datasets.splice(idx, 1);
  if (activeIdx.value >= props.datasets.length) {
    activeIdx.value = Math.max(0, props.datasets.length - 1);
  }
  emit('mutated');
}

function updateListField(key: 'dimensions' | 'metrics', raw: string) {
  if (!activeDs.value) return;
  activeDs.value[key] = raw
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
  emit('mutated');
}
</script>

<style scoped>
.dcm-body {
  display: flex;
  gap: 14px;
  min-height: 360px;
}
.dcm-sidebar {
  width: 220px;
  flex-shrink: 0;
  border-right: 1px solid var(--color-border-2);
  padding-right: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.dcm-side-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
}
.dcm-ds-item {
  position: relative;
  padding: 8px 10px;
  border: 1px solid var(--color-border-2);
  border-radius: 6px;
  cursor: pointer;
}
.dcm-ds-item.is-active {
  border-color: #165dff;
  background: #f0f5ff;
}
.dcm-ds-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}
.dcm-ds-sub {
  font-size: 11.5px;
  color: var(--color-text-3);
  margin-top: 3px;
}
.dcm-ds-del {
  position: absolute;
  top: 4px;
  right: 4px;
}
.dcm-editor {
  flex: 1;
  min-width: 0;
}
.dcm-field-chips {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
  padding: 8px;
  background: var(--color-fill-1);
  border-radius: 6px;
}
.dcm-chip-label {
  font-size: 12px;
  color: var(--color-text-2);
}
</style>
