<template>
  <div class="dmp-card">
    <a-tabs v-model:active-key="activeTab" type="rounded">
      <a-tab-pane key="dqc" title="DQC 质量门禁">
        <div class="dqc-panel">
          <!-- 顶部 4 个核心指标卡 -->
          <div class="dqc-kpi-grid">
            <div class="dqc-kpi-card">
              <div class="dqc-kpi-label">已配置 DQC 规则</div>
              <div class="dqc-kpi-val">{{ dqcRules.length }}</div>
              <div class="dqc-kpi-sub">覆盖 {{ coveredTableCount }} 张资产表</div>
            </div>
            <div class="dqc-kpi-card">
              <div class="dqc-kpi-label">阻断级 (BLOCK) 规则</div>
              <div class="dqc-kpi-val is-red">{{ blockRuleCount }}</div>
              <div class="dqc-kpi-sub">失败自动阻断下游任务</div>
            </div>
            <div class="dqc-kpi-card">
              <div class="dqc-kpi-label">最近校验通过率</div>
              <div class="dqc-kpi-val is-green">{{ passRate }}%</div>
              <div class="dqc-kpi-sub">基于最近 {{ dqcLogs.length }} 条校验日志</div>
            </div>
            <div class="dqc-kpi-card">
              <div class="dqc-kpi-label">异常失败记录</div>
              <div class="dqc-kpi-val" :class="{ 'is-red': failedLogCount > 0 }">{{ failedLogCount }}</div>
              <div class="dqc-kpi-sub">需关注数据质量波动</div>
            </div>
          </div>

          <!-- 工具栏 -->
          <div class="dqc-toolbar">
            <a-space wrap size="small">
              <a-select
                v-model="filterTableId"
                size="small"
                style="width: 260px"
                allow-clear
                placeholder="按资产表筛选（默认全部）"
                @change="loadDqc"
              >
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>

              <a-button
                type="primary"
                size="small"
                :loading="runningDqc"
                :disabled="!effectiveRunTableId"
                @click="runDqc(effectiveRunTableId!)"
              >
                执行所选表质量校验
              </a-button>
              <a-button size="small" :loading="loading" @click="loadDqc">刷新</a-button>
            </a-space>

            <a-button type="outline" size="small" @click="openNewRuleModal">
              <template #icon><icon-plus /></template>
              新增 DQC 规则
            </a-button>
          </div>

          <!-- DQC 规则列表 -->
          <a-table
            :data="dqcRules"
            :loading="loading"
            :pagination="{ pageSize: 8 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="规则编码" data-index="rule_code" :width="175">
                <template #cell="{ record }">
                  <span class="dqc-mono" style="font-weight: 600">{{ record.rule_code }}</span>
                </template>
              </a-table-column>
              <a-table-column title="目标资产表" :width="220">
                <template #cell="{ record }">
                  <span class="dqc-mono">{{ tableLabel(record.table_id) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="类型" data-index="rule_type" :width="120">
                <template #cell="{ record }">
                  <a-tag size="small" color="arcoblue">{{ record.rule_type }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="级别" data-index="severity" :width="85">
                <template #cell="{ record }">
                  <a-tag :color="record.severity === 'BLOCK' ? 'red' : 'orange'" bordered size="small">
                    {{ record.severity }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="阈值" data-index="threshold_expr" :width="85" />
              <a-table-column title="校验 SQL" data-index="check_expr" :ellipsis="true" :tooltip="true" />
              <a-table-column title="操作" :width="140" fixed="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="outline" @click="runDqc(record.table_id)">校验</a-button>
                    <a-popconfirm content="确认删除该 DQC 规则？" @ok="removeRule(record.id)">
                      <a-button size="mini" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>

          <!-- 最近校验日志 -->
          <div class="dmp-section-title" style="margin: 16px 0 8px">最近质量校验记录</div>
          <a-table
            :data="dqcLogs"
            :pagination="{ pageSize: 8 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="规则编码" data-index="rule_code" :width="180" />
              <a-table-column title="资产表" :width="210">
                <template #cell="{ record }">
                  <span class="dqc-mono">{{ tableLabel(record.table_id) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="状态" data-index="status" :width="95">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'PASSED' ? 'green' : 'red'" bordered size="small">
                    {{ record.status }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="实际值" data-index="actual_value" :width="95" />
              <a-table-column title="耗时(ms)" data-index="executed_ms" :width="95" />
              <a-table-column title="执行时间" data-index="executed_at" :width="175" />
            </template>
          </a-table>
        </div>
      </a-tab-pane>

      <a-tab-pane key="reconcile" title="ODS 数据对账与补齐">
        <ReconcilePanel />
      </a-tab-pane>
    </a-tabs>

    <!-- 新增 DQC 规则弹窗（带常用模板快速生成） -->
    <a-modal
      v-model:visible="ruleModalVisible"
      title="新增 DQC 数据质量规则"
      :width="620"
      :ok-loading="savingRule"
      @ok="submitRule"
    >
      <a-form :model="ruleForm" layout="vertical" size="small">
        <div class="dqc-tpl-bar">
          <span class="dqc-kpi-sub">常用模板一键填充：</span>
          <a-space size="mini" wrap>
            <a-button size="mini" @click="applyTemplate('NOT_NULL')">主键非空</a-button>
            <a-button size="mini" @click="applyTemplate('UNIQUENESS')">主键唯一性</a-button>
            <a-button size="mini" @click="applyTemplate('NON_NEG')">金额非负</a-button>
            <a-button size="mini" @click="applyTemplate('ROW_COUNT')">表非空(>0)</a-button>
          </a-space>
        </div>

        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="规则编码" required>
              <a-input v-model="ruleForm.ruleCode" placeholder="如 dqc_order_non_neg" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="目标数据表" required>
              <a-select v-model="ruleForm.tableId">
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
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
          <a-textarea
            v-model="ruleForm.checkExpr"
            :auto-size="{ minRows: 3, maxRows: 5 }"
            placeholder="SELECT COUNT(*) FROM dwd.dwd_trade_order_detail WHERE pay_amt < 0"
          />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import ReconcilePanel from '../components/ReconcilePanel.vue';

const activeTab = ref('dqc');
const loading = ref(false);
const runningDqc = ref(false);
const savingRule = ref(false);

const tableOptions = ref<Array<{ id: number; layer: string; fullName: string }>>([]);
const filterTableId = ref<number | undefined>(undefined);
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

const tableMap = computed(() => {
  const m = new Map<number, string>();
  tableOptions.value.forEach((t) => m.set(t.id, `[${t.layer}] ${t.fullName}`));
  return m;
});

function tableLabel(tableId: number) {
  return tableMap.value.get(tableId) || `Table #${tableId}`;
}

const effectiveRunTableId = computed(() => {
  if (filterTableId.value) return filterTableId.value;
  if (dqcRules.value.length) return dqcRules.value[0].table_id;
  return tableOptions.value[0]?.id;
});

const coveredTableCount = computed(() => new Set(dqcRules.value.map((r) => r.table_id)).size);
const blockRuleCount = computed(() => dqcRules.value.filter((r) => r.severity === 'BLOCK').length);
const failedLogCount = computed(() => dqcLogs.value.filter((l) => l.status !== 'PASSED').length);
const passRate = computed(() => {
  if (!dqcLogs.value.length) return 100;
  const passed = dqcLogs.value.filter((l) => l.status === 'PASSED').length;
  return Math.round((passed / dqcLogs.value.length) * 100);
});

async function loadTables() {
  try {
    const res = await dmpApi.listTables();
    tableOptions.value = (res.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
  } catch {
    // ignore
  }
}

async function loadDqc() {
  loading.value = true;
  try {
    const [rules, logs] = await Promise.all([
      dmpApi.listDqcRules(filterTableId.value),
      dmpApi.listDqcLogs(filterTableId.value, 50),
    ]);
    dqcRules.value = rules.items || [];
    dqcLogs.value = logs.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载 DQC 数据失败');
  } finally {
    loading.value = false;
  }
}

async function runDqc(tableId: number) {
  runningDqc.value = true;
  try {
    await dmpApi.runDqcForTable(tableId);
    Message.success(`已完成 ${tableLabel(tableId)} 的质量校验`);
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message || '执行质量校验失败');
    await loadDqc();
  } finally {
    runningDqc.value = false;
  }
}

async function removeRule(ruleId: number) {
  try {
    await dmpApi.deleteDqcRule(ruleId);
    Message.success('已删除 DQC 规则');
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

function selectedTableFullName(): string {
  const found = tableOptions.value.find((t) => t.id === ruleForm.tableId);
  return found ? found.fullName : 'dwd.dwd_trade_order_detail';
}

function applyTemplate(tpl: 'NOT_NULL' | 'UNIQUENESS' | 'NON_NEG' | 'ROW_COUNT') {
  const tbl = selectedTableFullName();
  const suffix = Date.now() % 1000;
  if (tpl === 'NOT_NULL') {
    ruleForm.ruleCode = `dqc_not_null_${suffix}`;
    ruleForm.ruleType = 'NOT_NULL';
    ruleForm.thresholdExpr = '== 0';
    ruleForm.checkExpr = `SELECT COUNT(*) FROM ${tbl} WHERE order_id IS NULL`;
  } else if (tpl === 'UNIQUENESS') {
    ruleForm.ruleCode = `dqc_unique_${suffix}`;
    ruleForm.ruleType = 'UNIQUENESS';
    ruleForm.thresholdExpr = '== 0';
    ruleForm.checkExpr = `SELECT COUNT(*) - COUNT(DISTINCT order_id) FROM ${tbl}`;
  } else if (tpl === 'NON_NEG') {
    ruleForm.ruleCode = `dqc_non_neg_${suffix}`;
    ruleForm.ruleType = 'CUSTOM_SQL';
    ruleForm.thresholdExpr = '== 0';
    ruleForm.checkExpr = `SELECT COUNT(*) FROM ${tbl} WHERE pay_amt < 0`;
  } else {
    ruleForm.ruleCode = `dqc_row_cnt_${suffix}`;
    ruleForm.ruleType = 'ROW_COUNT';
    ruleForm.thresholdExpr = '> 0';
    ruleForm.checkExpr = `SELECT COUNT(*) FROM ${tbl}`;
  }
}

function openNewRuleModal() {
  Object.assign(ruleForm, {
    ruleCode: `dqc_rule_${Date.now() % 1000}`,
    tableId: filterTableId.value || tableOptions.value[0]?.id || 1,
    ruleType: 'CUSTOM_SQL',
    severity: 'BLOCK',
    thresholdExpr: '== 0',
    checkExpr: `SELECT COUNT(*) FROM ${selectedTableFullName()} WHERE pay_amt < 0`,
  });
  ruleModalVisible.value = true;
}

async function submitRule() {
  savingRule.value = true;
  try {
    await dmpApi.createDqcRule({ ...ruleForm });
    Message.success('DQC 规则已创建');
    ruleModalVisible.value = false;
    await loadDqc();
  } catch (e: any) {
    Message.error(e.message || '创建失败');
  } finally {
    savingRule.value = false;
  }
}

onMounted(async () => {
  await loadTables();
  await loadDqc();
});
</script>

<style scoped>
.dqc-panel {
  margin-top: 8px;
}
.dqc-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.dqc-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
}
.dqc-kpi-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.dqc-kpi-val {
  font-size: 22px;
  font-weight: 700;
  margin: 4px 0 2px;
  color: var(--dmp-text);
}
.dqc-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.is-green { color: #00b42a; }
.is-red { color: #f53f3f; }
.dqc-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.dqc-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.dqc-tpl-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px dashed var(--dmp-border);
}
</style>
