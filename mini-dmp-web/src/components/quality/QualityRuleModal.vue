<template>
  <a-modal
    :visible="visible"
    :title="editingRule ? `编辑 DQC 规则：${editingRule.rule_code}` : '新增 DQC 数据质量规则'"
    :width="760"
    :ok-loading="saving"
    ok-text="保存规则"
    @ok="handleSave"
    @cancel="emit('update:visible', false)"
  >
    <a-form :model="form" layout="vertical" size="small">
      <!-- 模板快捷选择 -->
      <div class="q-tpl-bar" v-if="templates.length">
        <div class="q-tpl-title">DAMA 6 维度内置模板（点击自动填充默认维度与阈值）：</div>
        <div class="q-tpl-chips">
          <a-tag
            v-for="tpl in templates"
            :key="tpl.code"
            :color="form.ruleType === tpl.code ? 'arcoblue' : 'gray'"
            checkable
            :checked="form.ruleType === tpl.code"
            style="cursor: pointer"
            @click="selectTemplate(tpl)"
          >
            {{ tpl.displayName }}
          </a-tag>
        </div>
        <div class="q-tpl-desc" v-if="activeTemplate">
          维度：<b>{{ dimensionLabel(activeTemplate.dimension) }}</b> ｜ {{ activeTemplate.description }}
        </div>
      </div>

      <a-row :gutter="12">
        <a-col :span="10">
          <a-form-item label="规则编码" required>
            <a-input v-model="form.ruleCode" :disabled="!!editingRule" placeholder="如 dqc_order_non_neg" />
          </a-form-item>
        </a-col>
        <a-col :span="14">
          <a-form-item label="规则名称">
            <a-input v-model="form.ruleName" placeholder="留空将根据模板与字段自动命名" />
          </a-form-item>
        </a-col>
      </a-row>

      <a-row :gutter="12">
        <a-col :span="12">
          <a-form-item label="目标数据表（支持 DuckDB 与外部 JDBC）" required>
            <a-select v-model="form.tableId" allow-search>
              <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
                [{{ t.layer }}] {{ t.fullName }}
              </a-option>
            </a-select>
          </a-form-item>
        </a-col>
        <a-col :span="6">
          <a-form-item label="质量维度">
            <a-select v-model="form.dimension">
              <a-option value="COMPLETENESS">完整性</a-option>
              <a-option value="UNIQUENESS">唯一性</a-option>
              <a-option value="VALIDITY">有效性</a-option>
              <a-option value="CONSISTENCY">一致性</a-option>
              <a-option value="ACCURACY">准确性</a-option>
              <a-option value="TIMELINESS">及时性</a-option>
            </a-select>
          </a-form-item>
        </a-col>
        <a-col :span="6">
          <a-form-item label="告警级别">
            <a-select v-model="form.severity">
              <a-option value="BLOCK">BLOCK（阻断下游）</a-option>
              <a-option value="WARN">WARN（仅告警）</a-option>
            </a-select>
          </a-form-item>
        </a-col>
      </a-row>

      <a-row :gutter="12">
        <a-col :span="6">
          <a-form-item :label="activeTemplate?.requiresColumn ? '校验字段（必填）' : '校验字段（可选）'">
            <a-input v-model="form.columnName" placeholder="如 order_id / pay_amt" />
          </a-form-item>
        </a-col>
        <a-col :span="6">
          <a-form-item label="阈值判定模式">
            <a-select v-model="form.thresholdMode" @change="onThresholdModeChange">
              <a-option value="STATIC">静态阈值 (STATIC)</a-option>
              <a-option value="FLUCTUATION">同比/环比波动率</a-option>
              <a-option value="ZSCORE">动态基线 (k-Sigma)</a-option>
            </a-select>
          </a-form-item>
        </a-col>
        <a-col :span="6">
          <a-form-item label="阈值表达式" required>
            <a-input v-model="form.thresholdExpr" :placeholder="thresholdPlaceholder" />
          </a-form-item>
        </a-col>
        <a-col :span="6">
          <a-form-item label="分区过滤（${biz_date}）">
            <a-input v-model="form.partitionExpr" placeholder="可选，如 dt = '${biz_date}'" />
          </a-form-item>
        </a-col>
      </a-row>

      <a-form-item :label="checkExprLabel">
        <a-textarea
          v-model="form.checkExpr"
          :auto-size="{ minRows: 2, maxRows: 4 }"
          :placeholder="checkExprPlaceholder"
        />
      </a-form-item>

      <a-row :gutter="12">
        <a-col :span="18">
          <a-form-item label="自定义坏数据抽样 SQL（可选，内置模板自动生成）">
            <a-input v-model="form.sampleSql" placeholder="留空自动生成，如 SELECT * FROM tbl WHERE pay_amt < 0 LIMIT 20" />
          </a-form-item>
        </a-col>
        <a-col :span="6">
          <a-form-item label="抽样上限">
            <a-input-number v-model="form.sampleLimit" :min="1" :max="100" style="width: 100%" />
          </a-form-item>
        </a-col>
      </a-row>

      <!-- Dry-Run 试跑区 -->
      <div class="q-dryrun-box">
        <div class="q-dryrun-head">
          <a-space size="small">
            <a-button type="outline" size="mini" :loading="dryRunning" @click="runDryRun">
              试跑预览（Dry-Run）
            </a-button>
            <a-input
              v-model="dryRunBizDate"
              size="mini"
              style="width: 130px"
              placeholder="业务日期 YYYY-MM-DD"
            />
            <span class="q-muted">不落库、不告警、不阻断，直接查看实际值与坏数据样本</span>
          </a-space>
        </div>

        <div v-if="dryRunResult" class="q-dryrun-res">
          <a-space wrap size="small" style="margin-bottom: 6px">
            <a-tag :color="dryRunResult.passed ? 'green' : 'red'" bordered>
              {{ dryRunResult.status }}
            </a-tag>
            <span>实际值：<b>{{ dryRunResult.actualValue }}</b></span>
            <span v-if="dryRunResult.baselineValue != null">基线：<b>{{ dryRunResult.baselineValue }}</b></span>
            <span v-if="dryRunResult.deviationPct != null">波动：<b>{{ dryRunResult.deviationPct > 0 ? '+' : '' }}{{ dryRunResult.deviationPct }}%</b></span>
            <span>期望：<code>{{ dryRunResult.expectedDesc }}</code></span>
            <span>引擎：<a-tag size="small">{{ dryRunResult.engineType }}</a-tag></span>
            <span>耗时：{{ dryRunResult.executedMs }} ms</span>
            <span v-if="dryRunResult.sampleCount > 0" style="color: #f53f3f">
              抽样异常行：{{ dryRunResult.sampleCount }} 条
            </span>
          </a-space>
          <div v-if="dryRunResult.errorMessage" class="q-dryrun-err">
            {{ dryRunResult.errorMessage }}
          </div>
          <div v-if="dryRunResult.compiledCheckSql" class="q-dryrun-sql">
            编译后 SQL：<code>{{ dryRunResult.compiledCheckSql }}</code>
          </div>
          <a-table
            v-if="dryRunResult.sampleRows?.length"
            :data="dryRunResult.sampleRows"
            :pagination="false"
            size="mini"
            :scroll="{ x: '100%', y: 140 }"
            style="margin-top: 8px"
          >
            <template #columns>
              <a-table-column
                v-for="col in dryRunSampleColumns"
                :key="col"
                :title="col"
                :data-index="col"
                :ellipsis="true"
                :tooltip="true"
              />
            </template>
          </a-table>
        </div>
      </div>
    </a-form>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  editingRule: any | null;
  templates: any[];
  tableOptions: Array<{ id: number; layer: string; fullName: string }>;
  defaultTableId?: number;
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
  (e: 'saved'): void;
}>();

const saving = ref(false);
const dryRunning = ref(false);
const dryRunBizDate = ref(new Date().toISOString().slice(0, 10));
const dryRunResult = ref<any>(null);

const form = reactive({
  ruleCode: '',
  ruleName: '',
  tableId: 1,
  columnName: '',
  ruleType: 'NOT_NULL',
  dimension: 'COMPLETENESS',
  thresholdMode: 'STATIC',
  thresholdExpr: '== 0',
  partitionExpr: '',
  checkExpr: '',
  sampleSql: '',
  sampleLimit: 20,
  severity: 'BLOCK',
  enabled: true,
});

const activeTemplate = computed(() =>
  props.templates.find((t) => t.code === form.ruleType) || null
);

const checkExprLabel = computed(() => {
  if (form.ruleType === 'CUSTOM_SQL') return '校验 SQL（返回单个数值用于阈值比对）';
  if (form.ruleType === 'RANGE') return '范围参数（格式：min,max，如 0,10000）';
  if (form.ruleType === 'ENUM_SET') return '合法枚举值集合（逗号分隔，如 PAID,SHIPPED,DONE）';
  if (form.ruleType === 'REGEX') return '正则表达式（如 ^1[3-9]\\d{9}$）';
  if (form.ruleType === 'REF_INTEGRITY') return '父表关联键（格式：schema.table.column）';
  return '校验 SQL / 参数（内置模板可留空自动生成，也可直接填写 SELECT SQL 覆盖）';
});

const checkExprPlaceholder = computed(() => {
  if (form.ruleType === 'RANGE') return '0,10000';
  if (form.ruleType === 'ENUM_SET') return 'PAID,SHIPPED,DONE';
  if (form.ruleType === 'REGEX') return '^[A-Za-z0-9_]+$';
  if (form.ruleType === 'REF_INTEGRITY') return 'dim.dim_store.store_id';
  return '内置模板留空即自动生成；自定义 SQL 请以 SELECT 开头';
});

const thresholdPlaceholder = computed(() => {
  if (form.thresholdMode === 'FLUCTUATION') return 'DOD <= 20% / WOW <= 30% / AVG7 <= 25%';
  if (form.thresholdMode === 'ZSCORE') return '3-SIGMA / 7D:2.5-SIGMA';
  return '== 0 / > 0 / >= 100 / BETWEEN 1 AND 500';
});

function onThresholdModeChange(mode: any) {
  if (mode === 'FLUCTUATION') {
    form.thresholdExpr = 'DOD <= 20%';
  } else if (mode === 'ZSCORE') {
    form.thresholdExpr = '3-SIGMA';
  } else {
    form.thresholdExpr = activeTemplate.value?.defaultThresholdExpr || '== 0';
  }
}

const dryRunSampleColumns = computed(() => {
  const rows = dryRunResult.value?.sampleRows || [];
  return rows.length ? Object.keys(rows[0]) : [];
});

const DIM_LABELS: Record<string, string> = {
  COMPLETENESS: '完整性',
  UNIQUENESS: '唯一性',
  VALIDITY: '有效性',
  CONSISTENCY: '一致性',
  ACCURACY: '准确性',
  TIMELINESS: '及时性',
};

function dimensionLabel(dim: string) {
  return DIM_LABELS[dim] || dim;
}

function selectTemplate(tpl: any) {
  form.ruleType = tpl.code;
  form.dimension = tpl.dimension;
  form.thresholdExpr = tpl.defaultThresholdExpr || '== 0';
  if (!props.editingRule) {
    form.checkExpr = '';
    form.ruleCode = `dqc_${tpl.code.toLowerCase()}_${Date.now() % 1000}`;
  }
}

watch(
  () => props.visible,
  (open) => {
    if (!open) return;
    dryRunResult.value = null;
    if (props.editingRule) {
      const r = props.editingRule;
      Object.assign(form, {
        ruleCode: r.rule_code || '',
        ruleName: r.rule_name || '',
        tableId: r.table_id,
        columnName: r.column_name || '',
        ruleType: r.rule_type || 'CUSTOM_SQL',
        dimension: r.dimension || 'ACCURACY',
        thresholdMode: r.threshold_mode || 'STATIC',
        thresholdExpr: r.threshold_expr || '== 0',
        partitionExpr: r.partition_expr || '',
        checkExpr: r.check_expr || '',
        sampleSql: r.sample_sql || '',
        sampleLimit: r.sample_limit || 20,
        severity: r.severity || 'WARN',
        enabled: r.enabled !== false,
      });
    } else {
      Object.assign(form, {
        ruleCode: `dqc_not_null_${Date.now() % 1000}`,
        ruleName: '',
        tableId: props.defaultTableId || props.tableOptions[0]?.id || 1,
        columnName: '',
        ruleType: 'NOT_NULL',
        dimension: 'COMPLETENESS',
        thresholdMode: 'STATIC',
        thresholdExpr: '== 0',
        partitionExpr: '',
        checkExpr: '',
        sampleSql: '',
        sampleLimit: 20,
        severity: 'BLOCK',
        enabled: true,
      });
    }
  }
);

async function runDryRun() {
  dryRunning.value = true;
  try {
    dryRunResult.value = await dmpApi.dryRunDqcRule({ ...form }, dryRunBizDate.value || undefined);
  } catch (e: any) {
    Message.error(e.message || '试跑失败');
  } finally {
    dryRunning.value = false;
  }
}

async function handleSave() {
  if (!form.ruleCode.trim()) {
    Message.warning('请填写规则编码');
    return;
  }
  saving.value = true;
  try {
    if (props.editingRule) {
      await dmpApi.updateDqcRule(props.editingRule.id, { ...form });
      Message.success('DQC 规则已更新');
    } else {
      await dmpApi.createDqcRule({ ...form });
      Message.success('DQC 规则已创建');
    }
    emit('update:visible', false);
    emit('saved');
  } catch (e: any) {
    Message.error(e.message || '保存失败');
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.q-tpl-bar {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px dashed var(--dmp-border);
  background: var(--dmp-bg);
  margin-bottom: 12px;
}
.q-tpl-title {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  margin-bottom: 6px;
}
.q-tpl-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.q-tpl-desc {
  margin-top: 6px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.q-dryrun-box {
  margin-top: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
}
.q-dryrun-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.q-muted {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.q-dryrun-res {
  margin-top: 10px;
  font-size: 12px;
}
.q-dryrun-err {
  color: #f53f3f;
  margin-bottom: 4px;
}
.q-dryrun-sql {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  word-break: break-all;
}
</style>
