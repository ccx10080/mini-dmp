<template>
  <div class="reconcile-panel">
    <!-- 顶部 4 个核心指标卡 -->
    <div class="rec-kpi-grid">
      <div class="rec-kpi-card">
        <div class="rec-kpi-label">对账规则数</div>
        <div class="rec-kpi-value">{{ rules.length }}</div>
        <div class="rec-kpi-sub">支持冷热封账 & 三级下钻</div>
      </div>
      <div class="rec-kpi-card">
        <div class="rec-kpi-label">已对齐 / 已修复</div>
        <div class="rec-kpi-value is-green">{{ matchedOrHealedCount }}</div>
        <div class="rec-kpi-sub">最近 {{ runs.length }} 次对账记录</div>
      </div>
      <div class="rec-kpi-card">
        <div class="rec-kpi-label">待补齐异常任务</div>
        <div class="rec-kpi-value" :class="{ 'is-red': pendingDiffCount > 0 }">{{ pendingDiffCount }}</div>
        <div class="rec-kpi-sub">发现行数或汇总差异</div>
      </div>
      <div class="rec-kpi-card">
        <div class="rec-kpi-label">累计自动补齐行数</div>
        <div class="rec-kpi-value is-blue">{{ totalHealedRows }}</div>
        <div class="rec-kpi-sub">PK Upsert / 按日原子重抽</div>
      </div>
    </div>

    <!-- 规则列表 -->
    <div class="rec-section-bar">
      <div class="dmp-section-title" style="margin: 0">生产库 ↔ ODS 对账规则</div>
      <a-space>
        <a-button size="small" :loading="injectingDemo" @click="injectDemoDiff">
          重造演示差异
        </a-button>
        <a-button size="small" :loading="loading" @click="loadAll">刷新</a-button>
        <a-button type="primary" size="small" @click="openCreateModal">
          <template #icon><icon-plus /></template>
          新建对账规则
        </a-button>
      </a-space>
    </div>

    <a-table
      :data="rules"
      :loading="loading"
      :pagination="false"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="规则名称 / 编码" :width="230">
          <template #cell="{ record }">
            <div class="rec-cell-title">{{ record.rule_name }}</div>
            <div class="rec-cell-code">{{ record.rule_code }}</div>
          </template>
        </a-table-column>
        <a-table-column title="源表（生产库）→ 目标表（ODS）" :width="300">
          <template #cell="{ record }">
            <div class="rec-mono">[{{ record.source_ds_code }}] {{ record.source_table }}</div>
            <div class="rec-mono rec-arrow">↳ [{{ record.target_ds_code }}] {{ record.target_table }}</div>
          </template>
        </a-table-column>
        <a-table-column title="主键 / 时间列 / 校验汇总列" :width="210">
          <template #cell="{ record }">
            <a-space size="mini" wrap>
              <a-tag size="small" color="arcoblue">PK: {{ record.pk_column }}</a-tag>
              <a-tag size="small" color="cyan">T: {{ record.time_column }}</a-tag>
              <a-tag v-if="record.sum_column" size="small" color="purple">SUM: {{ record.sum_column }}</a-tag>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="冷数据封账 / 熔断策略" :width="210">
          <template #cell="{ record }">
            <div class="rec-sub-text">
              封账水位: <strong>{{ record.frozen_before_date || '不跳过' }}</strong>
            </div>
            <div class="rec-sub-text">
              熔断: {{ record.max_heal_rows }} 行 · 多出: {{ extraPolicyLabel(record.extra_row_policy) }}
            </div>
          </template>
        </a-table-column>
        <a-table-column title="操作" :width="200" fixed="right">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-button
                type="primary"
                size="mini"
                :loading="runningRuleCode === record.rule_code"
                @click="runRule(record.rule_code)"
              >
                执行对账
              </a-button>
              <a-button size="mini" @click="openEditModal(record)">编辑</a-button>
              <a-popconfirm content="确认删除该对账规则？" @ok="deleteRule(record.rule_code)">
                <a-button size="mini" status="danger">删除</a-button>
              </a-popconfirm>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>

    <!-- 对账执行记录 -->
    <div class="rec-section-bar" style="margin-top: 18px">
      <div class="dmp-section-title" style="margin: 0">最近对账与补齐记录</div>
      <span class="rec-sub-text">点击「诊断与补齐」查看年→月→日时间树下钻及主键级差异</span>
    </div>

    <a-table
      :data="runs"
      :pagination="{ pageSize: 8 }"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="ID" data-index="id" :width="60" />
        <a-table-column title="规则" :width="200">
          <template #cell="{ record }">
            <div class="rec-cell-title">{{ record.rule_name || record.rule_code }}</div>
            <div class="rec-cell-code">{{ record.created_at }}</div>
          </template>
        </a-table-column>
        <a-table-column title="源 vs ODS 行数" :width="150">
          <template #cell="{ record }">
            <span class="rec-mono">{{ record.source_count }}</span>
            <span style="margin: 0 4px; color: var(--dmp-text-secondary)">/</span>
            <span class="rec-mono" :class="{ 'is-red': record.source_count !== record.target_count }">
              {{ record.target_count }}
            </span>
          </template>
        </a-table-column>
        <a-table-column title="源 vs ODS 汇总值" :width="180">
          <template #cell="{ record }">
            <span class="rec-mono">{{ formatNum(record.source_sum) }}</span>
            <span style="margin: 0 4px; color: var(--dmp-text-secondary)">/</span>
            <span
              class="rec-mono"
              :class="{ 'is-red': Math.abs((record.source_sum || 0) - (record.target_sum || 0)) > 0.005 }"
            >
              {{ formatNum(record.target_sum) }}
            </span>
          </template>
        </a-table-column>
        <a-table-column title="差异分布" :width="210">
          <template #cell="{ record }">
            <a-space size="mini" wrap>
              <a-tag v-if="record.missing_count > 0" size="small" color="red">漏采 {{ record.missing_count }}</a-tag>
              <a-tag v-if="record.mismatch_count > 0" size="small" color="orange">值异 {{ record.mismatch_count }}</a-tag>
              <a-tag v-if="record.extra_count > 0" size="small" color="purple">多出 {{ record.extra_count }}</a-tag>
              <a-tag
                v-if="!record.missing_count && !record.mismatch_count && !record.extra_count"
                size="small"
                color="green"
              >
                0 差异
              </a-tag>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="状态 / 通道" :width="150">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-tag :color="statusColor(record.status)" bordered size="small">
                {{ statusLabel(record.status) }}
              </a-tag>
              <a-tag v-if="record.heal_mode_used" size="small" color="arcoblue">
                {{ record.heal_mode_used }}
              </a-tag>
              <a-tag
                v-else-if="record.recommended_mode && record.recommended_mode !== 'NONE'"
                size="small"
                color="gray"
              >
                推荐 {{ record.recommended_mode }}
              </a-tag>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="耗时" :width="85">
          <template #cell="{ record }">{{ record.duration_ms }} ms</template>
        </a-table-column>
        <a-table-column title="操作" :width="125" fixed="right">
          <template #cell="{ record }">
            <a-button
              :type="record.status === 'DIFF_FOUND' ? 'primary' : 'outline'"
              size="mini"
              @click="openDiagnosis(record)"
            >
              诊断与补齐
            </a-button>
          </template>
        </a-table-column>
      </template>
    </a-table>

    <!-- 新建 / 编辑对账规则弹窗 -->
    <a-modal
      v-model:visible="ruleModalVisible"
      :title="editingRule ? '编辑 ODS 对账规则' : '新建 ODS 对账规则'"
      :width="680"
      :ok-loading="savingRule"
      @ok="submitRule"
    >
      <a-form :model="ruleForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="规则编码" required>
              <a-input v-model="ruleForm.ruleCode" :disabled="editingRule" placeholder="如 rec_trade_order_ods" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="规则名称" required>
              <a-input v-model="ruleForm.ruleName" placeholder="如 交易订单生产库 ↔ ODS 对账" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item label="生产源数据源" required>
              <a-select v-model="ruleForm.sourceDsCode" allow-create allow-search>
                <a-option v-for="ds in datasourceOptions" :key="ds.code" :value="ds.code">
                  {{ ds.code }} ({{ ds.type }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="14">
            <a-form-item label="生产源表名 (schema.table)" required>
              <a-select v-model="ruleForm.sourceTable" allow-create allow-search placeholder="选择或输入源表名">
                <a-option v-for="t in tableOptions" :key="'s_' + t.fullName" :value="t.fullName">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item label="目标 ODS 数据源" required>
              <a-select v-model="ruleForm.targetDsCode" allow-create allow-search>
                <a-option v-for="ds in datasourceOptions" :key="'t_' + ds.code" :value="ds.code">
                  {{ ds.code }} ({{ ds.type }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="14">
            <a-form-item label="目标 ODS 表名 (schema.table)" required>
              <a-select v-model="ruleForm.targetTable" allow-create allow-search placeholder="选择或输入 ODS 表名">
                <a-option v-for="t in tableOptions" :key="'t_' + t.fullName" :value="t.fullName">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="业务主键列 (PK)" required>
              <a-input v-model="ruleForm.pkColumn" placeholder="如 order_id" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="时间分区列（走索引范围）" required>
              <a-input v-model="ruleForm.timeColumn" placeholder="如 pay_date / created_at" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="宏观校验汇总列 (SUM)">
              <a-input v-model="ruleForm.sumColumn" placeholder="如 pay_amt（可选）" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="主键级比对字段（逗号分隔，用于发现值不一致）">
          <a-input v-model="ruleForm.compareColumns" placeholder="如 pay_amt,channel_code,store_id" />
        </a-form-item>

        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="冷数据封账水位（之前跳过）">
              <a-input v-model="ruleForm.frozenBeforeDate" placeholder="YYYY-MM-DD 如 2025-12-31" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="PK Upsert 熔断阈值（行）">
              <a-input-number v-model="ruleForm.maxHealRows" :min="100" :step="1000" style="width: 100%" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="ODS 多出脏行处理策略">
              <a-select v-model="ruleForm.extraRowPolicy">
                <a-option value="MARK_DELETED">逻辑软删 (_dmp_deleted)</a-option>
                <a-option value="DELETE">物理删除 (DELETE)</a-option>
                <a-option value="IGNORE">仅告警不删 (IGNORE)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="对账发现差异后自动执行补齐">
          <a-switch v-model="ruleForm.autoHeal" />
          <span class="rec-sub-text" style="margin-left: 8px">
            开启后将按熔断阈值自动选择 PK Upsert 或按日原子重抽并二次复核
          </span>
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 诊断与一键补齐抽屉 -->
    <a-drawer
      v-model:visible="drawerVisible"
      :width="820"
      :footer="false"
      unmount-on-close
    >
      <template #title>
        <a-space>
          <span>对账诊断与差异补齐</span>
          <a-tag v-if="activeRun" :color="statusColor(activeRun.status)" bordered size="small">
            {{ statusLabel(activeRun.status) }}
          </a-tag>
        </a-space>
      </template>

      <div v-if="activeRun" class="rec-drawer-body">
        <!-- 顶部诊断摘要与双通道补齐按钮 -->
        <div class="rec-summary-box">
          <div class="rec-summary-msg">{{ activeRun.message }}</div>
          <div class="rec-summary-meta">
            <span>规则：<strong>{{ activeRun.rule_name || activeRun.rule_code }}</strong></span>
            <span>源行数：<strong>{{ activeRun.source_count }}</strong> / ODS：<strong>{{ activeRun.target_count }}</strong></span>
            <span>源汇总：<strong>{{ formatNum(activeRun.source_sum) }}</strong> / ODS：<strong>{{ formatNum(activeRun.target_sum) }}</strong></span>
            <span v-if="activeRun.healed_rows > 0">已补齐：<strong>{{ activeRun.healed_rows }} 行</strong></span>
          </div>

          <div v-if="activeRun.diffDays?.length" class="rec-diff-days-row">
            <span class="rec-sub-text">异常日期切片：</span>
            <a-space size="mini" wrap>
              <a-tag v-for="d in activeRun.diffDays" :key="d" color="red" size="small">{{ d }}</a-tag>
            </a-space>
          </div>

          <div v-if="activeRun.status === 'DIFF_FOUND'" class="rec-heal-actions">
            <a-button
              type="primary"
              size="small"
              :loading="healingMode === 'PK_UPSERT'"
              @click="executeHeal('PK_UPSERT')"
            >
              一键定点补齐 (PK Upsert)
            </a-button>
            <a-button
              type="outline"
              status="warning"
              size="small"
              :loading="healingMode === 'SLICE_RELOAD'"
              @click="executeHeal('SLICE_RELOAD')"
            >
              按异常日原子重抽 (Slice Reload)
            </a-button>
            <span class="rec-sub-text">
              推荐通道：<strong>{{ activeRun.recommended_mode }}</strong>（补齐后将自动二次复核）
            </span>
          </div>
        </div>

        <a-tabs v-model:active-key="drawerTab" type="line" style="margin-top: 12px">
          <!-- Tab 1: 年 -> 月 -> 日时间树下钻 -->
          <a-tab-pane key="tree" title="年 → 月 → 日时间树下钻">
            <div v-if="!flatDrillRows.length" class="rec-empty">暂无时间切片下钻数据</div>
            <a-table
              v-else
              :data="flatDrillRows"
              :pagination="false"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="时间切片（年 / 月 / 日）" :width="210">
                  <template #cell="{ record }">
                    <span :style="{ paddingLeft: record.indent + 'px' }" class="rec-tree-label">
                      <a-tag size="small" :color="levelColor(record.level)" style="margin-right: 6px">
                        {{ record.level }}
                      </a-tag>
                      <span class="rec-mono">{{ record.label }}</span>
                    </span>
                  </template>
                </a-table-column>
                <a-table-column title="状态" :width="100">
                  <template #cell="{ record }">
                    <a-tag :color="nodeStatusColor(record.status)" size="small" bordered>
                      {{ nodeStatusLabel(record.status) }}
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="生产库行数" :width="105">
                  <template #cell="{ record }">
                    <span class="rec-mono">{{ record.status === 'FROZEN' ? '-' : record.sourceCount }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="ODS 行数" :width="105">
                  <template #cell="{ record }">
                    <span
                      class="rec-mono"
                      :class="{ 'is-red': record.status === 'DIFF' && record.sourceCount !== record.targetCount }"
                    >
                      {{ record.status === 'FROZEN' ? '-' : record.targetCount }}
                    </span>
                  </template>
                </a-table-column>
                <a-table-column title="生产库汇总" :width="120">
                  <template #cell="{ record }">
                    <span class="rec-mono">{{ record.status === 'FROZEN' ? '-' : formatNum(record.sourceSum) }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="ODS 汇总" :width="120">
                  <template #cell="{ record }">
                    <span
                      class="rec-mono"
                      :class="{
                        'is-red':
                          record.status === 'DIFF' &&
                          Math.abs((record.sourceSum || 0) - (record.targetSum || 0)) > 0.005,
                      }"
                    >
                      {{ record.status === 'FROZEN' ? '-' : formatNum(record.targetSum) }}
                    </span>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </a-tab-pane>

          <!-- Tab 2: 主键级差异明细对比 -->
          <a-tab-pane key="details" :title="`主键级差异明细 (${activeRun.diffDetails?.length || 0})`">
            <div v-if="!activeRun.diffDetails?.length" class="rec-empty">无主键级差异明细</div>
            <a-table
              v-else
              :data="activeRun.diffDetails"
              :pagination="{ pageSize: 10 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="异常日期" data-index="day" :width="105" />
                <a-table-column title="主键 (PK)" data-index="pk" :width="130">
                  <template #cell="{ record }">
                    <span class="rec-mono" style="font-weight: 600">{{ record.pk }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="差异类型" :width="120">
                  <template #cell="{ record }">
                    <a-tag :color="diffTypeColor(record.diffType)" size="small" bordered>
                      {{ diffTypeLabel(record.diffType) }}
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="生产库 vs ODS 字段对比">
                  <template #cell="{ record }">
                    <div v-if="record.diffType === 'VALUE_MISMATCH'" class="rec-diff-compare">
                      <div v-for="col in record.changedColumns || []" :key="col" class="rec-diff-line">
                        <span class="rec-diff-col">{{ col }}</span>：
                        <span class="rec-val-src">源 {{ record.sourceValues?.[col] }}</span>
                        <span style="margin: 0 5px">→</span>
                        <span class="rec-val-tgt">ODS {{ record.targetValues?.[col] }}</span>
                      </div>
                    </div>
                    <div v-else-if="record.diffType === 'MISSING_IN_ODS'" class="rec-diff-compare">
                      <span class="rec-val-src">源库存在：{{ formatRowBrief(record.sourceValues) }}</span>
                    </div>
                    <div v-else class="rec-diff-compare">
                      <span class="rec-val-tgt">ODS 多出：{{ formatRowBrief(record.targetValues) }}</span>
                    </div>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </a-tab-pane>
        </a-tabs>
      </div>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

interface DrillNode {
  level: 'YEAR' | 'MONTH' | 'DAY';
  label: string;
  status: 'FROZEN' | 'MATCHED' | 'DIFF';
  sourceCount?: number;
  targetCount?: number;
  sourceSum?: number;
  targetSum?: number;
  children?: DrillNode[];
}

const loading = ref(false);
const injectingDemo = ref(false);
const savingRule = ref(false);
const runningRuleCode = ref('');
const healingMode = ref('');

const rules = ref<any[]>([]);
const runs = ref<any[]>([]);
const datasourceOptions = ref<Array<{ code: string; type: string }>>([]);
const tableOptions = ref<Array<{ layer: string; fullName: string }>>([]);

const ruleModalVisible = ref(false);
const editingRule = ref(false);
const ruleForm = reactive({
  ruleCode: '',
  ruleName: '',
  sourceDsCode: 'ds_local_duckdb',
  sourceTable: '',
  targetDsCode: 'ds_local_duckdb',
  targetTable: '',
  pkColumn: 'order_id',
  timeColumn: 'pay_date',
  sumColumn: 'pay_amt',
  compareColumns: 'pay_amt,channel_code,store_id',
  frozenBeforeDate: '2025-12-31',
  maxHealRows: 10000,
  extraRowPolicy: 'MARK_DELETED',
  autoHeal: false,
});

const drawerVisible = ref(false);
const drawerTab = ref('tree');
const activeRun = ref<any>(null);

const matchedOrHealedCount = computed(() =>
  runs.value.filter((r) => r.status === 'MATCHED' || r.status === 'HEALED').length
);
const pendingDiffCount = computed(() =>
  runs.value.filter((r) => r.status === 'DIFF_FOUND').length
);
const totalHealedRows = computed(() =>
  runs.value.reduce((acc, r) => acc + (Number(r.healed_rows) || 0), 0)
);

const flatDrillRows = computed(() => {
  const tree: DrillNode[] = activeRun.value?.drillTree || [];
  const rows: Array<DrillNode & { indent: number }> = [];
  const walk = (nodes: DrillNode[], depth: number) => {
    for (const n of nodes) {
      rows.push({ ...n, indent: depth * 22 });
      if (n.children && n.children.length) {
        walk(n.children, depth + 1);
      }
    }
  };
  walk(tree, 0);
  return rows;
});

function formatNum(v: any): string {
  const n = Number(v);
  if (Number.isNaN(n)) return '0';
  return n.toLocaleString('zh-CN', { maximumFractionDigits: 2 });
}

function formatRowBrief(obj: Record<string, any> | null | undefined): string {
  if (!obj) return '-';
  return Object.entries(obj)
    .map(([k, v]) => `${k}=${v}`)
    .join(', ');
}

function extraPolicyLabel(policy: string): string {
  if (policy === 'DELETE') return '物理删除';
  if (policy === 'IGNORE') return '仅告警';
  return '逻辑软删';
}

function statusColor(status: string): string {
  if (status === 'MATCHED') return 'green';
  if (status === 'HEALED') return 'arcoblue';
  if (status === 'DIFF_FOUND') return 'red';
  return 'gray';
}

function statusLabel(status: string): string {
  if (status === 'MATCHED') return '完全对齐';
  if (status === 'HEALED') return '已补齐对齐';
  if (status === 'DIFF_FOUND') return '发现差异';
  return status || '-';
}

function levelColor(level: string): string {
  if (level === 'YEAR') return 'arcoblue';
  if (level === 'MONTH') return 'purple';
  return 'cyan';
}

function nodeStatusColor(status: string): string {
  if (status === 'FROZEN') return 'gray';
  if (status === 'MATCHED') return 'green';
  return 'red';
}

function nodeStatusLabel(status: string): string {
  if (status === 'FROZEN') return '已封账跳过';
  if (status === 'MATCHED') return '一致';
  return '存在差异';
}

function diffTypeColor(type: string): string {
  if (type === 'MISSING_IN_ODS') return 'red';
  if (type === 'VALUE_MISMATCH') return 'orange';
  return 'purple';
}

function diffTypeLabel(type: string): string {
  if (type === 'MISSING_IN_ODS') return 'ODS 漏采';
  if (type === 'VALUE_MISMATCH') return '字段值不一致';
  return 'ODS 多出脏行';
}

async function loadMetaOptions() {
  try {
    const [dsRes, tblRes] = await Promise.all([dmpApi.listDatasources(), dmpApi.listTables()]);
    datasourceOptions.value = (dsRes.items || []).map((d: any) => ({
      code: d.code || d.ds_code,
      type: d.type || d.ds_type || 'JDBC',
    }));
    tableOptions.value = (tblRes.items || []).map((t: any) => ({
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
  } catch {
    // ignore
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [ruleRes, runRes] = await Promise.all([
      dmpApi.listReconcileRules(),
      dmpApi.listReconcileRuns(30),
    ]);
    rules.value = ruleRes.items || [];
    runs.value = runRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载对账数据失败');
  } finally {
    loading.value = false;
  }
}

function openCreateModal() {
  editingRule.value = false;
  Object.assign(ruleForm, {
    ruleCode: `rec_rule_${Date.now() % 10000}`,
    ruleName: '',
    sourceDsCode: 'ds_local_duckdb',
    sourceTable: 'dwd.dwd_trade_order_detail',
    targetDsCode: 'ds_local_duckdb',
    targetTable: 'ods.ods_reconcile_demo_orders',
    pkColumn: 'order_id',
    timeColumn: 'pay_date',
    sumColumn: 'pay_amt',
    compareColumns: 'pay_amt,channel_code,store_id',
    frozenBeforeDate: '2025-12-31',
    maxHealRows: 10000,
    extraRowPolicy: 'MARK_DELETED',
    autoHeal: false,
  });
  ruleModalVisible.value = true;
}

function openEditModal(record: any) {
  editingRule.value = true;
  Object.assign(ruleForm, {
    ruleCode: record.rule_code,
    ruleName: record.rule_name,
    sourceDsCode: record.source_ds_code,
    sourceTable: record.source_table,
    targetDsCode: record.target_ds_code,
    targetTable: record.target_table,
    pkColumn: record.pk_column,
    timeColumn: record.time_column,
    sumColumn: record.sum_column || '',
    compareColumns: record.compare_columns || '',
    frozenBeforeDate: record.frozen_before_date || '',
    maxHealRows: Number(record.max_heal_rows) || 10000,
    extraRowPolicy: record.extra_row_policy || 'MARK_DELETED',
    autoHeal: Boolean(record.auto_heal),
  });
  ruleModalVisible.value = true;
}

async function submitRule() {
  savingRule.value = true;
  try {
    await dmpApi.saveReconcileRule({ ...ruleForm });
    Message.success(editingRule.value ? '对账规则已更新' : '对账规则已创建');
    ruleModalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '保存规则失败');
  } finally {
    savingRule.value = false;
  }
}

async function deleteRule(ruleCode: string) {
  try {
    await dmpApi.deleteReconcileRule(ruleCode);
    Message.success('已删除对账规则');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

async function injectDemoDiff() {
  injectingDemo.value = true;
  try {
    const res = await dmpApi.injectReconcileDemoDiff();
    Message.success(
      `已重造演示差异：漏采 ${res.missingInjected} 条、金额篡改 ${res.mismatchInjected} 条、多出 ${res.extraInjected} 条`
    );
  } catch (e: any) {
    Message.error(e.message || '重造演示差异失败');
  } finally {
    injectingDemo.value = false;
  }
}

async function runRule(ruleCode: string) {
  runningRuleCode.value = ruleCode;
  try {
    const run = await dmpApi.runReconcileRule(ruleCode);
    await loadAll();
    activeRun.value = run;
    drawerTab.value = run.diffDetails?.length ? 'details' : 'tree';
    drawerVisible.value = true;
    if (run.status === 'MATCHED') {
      Message.success('对账完成：源库与 ODS 完全一致');
    } else if (run.status === 'HEALED') {
      Message.success('对账并自动补齐完成');
    } else {
      Message.warning(run.message || '发现数据差异，请查看诊断并补齐');
    }
  } catch (e: any) {
    Message.error(e.message || '执行对账失败');
  } finally {
    runningRuleCode.value = '';
  }
}

function openDiagnosis(record: any) {
  activeRun.value = record;
  drawerTab.value = 'tree';
  drawerVisible.value = true;
}

async function executeHeal(mode: 'PK_UPSERT' | 'SLICE_RELOAD') {
  if (!activeRun.value?.id) return;
  healingMode.value = mode;
  try {
    const updated = await dmpApi.healReconcileRun(activeRun.value.id, mode);
    activeRun.value = updated;
    await loadAll();
    if (updated.status === 'HEALED') {
      Message.success(updated.message || '差异补齐并复核对齐成功');
    } else {
      Message.warning(updated.message || '补齐完成但仍有残余差异');
    }
  } catch (e: any) {
    Message.error(e.message || '差异补齐失败');
  } finally {
    healingMode.value = '';
  }
}

onMounted(() => {
  loadMetaOptions();
  loadAll();
});
</script>

<style scoped>
.reconcile-panel {
  margin-top: 8px;
}
.rec-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
.rec-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
}
.rec-kpi-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.rec-kpi-value {
  font-size: 24px;
  font-weight: 700;
  margin: 4px 0 2px;
  color: var(--dmp-text);
}
.rec-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.is-green {
  color: #00b42a;
}
.is-red {
  color: #f53f3f;
  font-weight: 600;
}
.is-blue {
  color: #165dff;
}
.rec-section-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.rec-cell-title {
  font-weight: 600;
  font-size: 13px;
  color: var(--dmp-text);
}
.rec-cell-code {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  font-family: ui-monospace, monospace;
}
.rec-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.rec-arrow {
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
.rec-sub-text {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.rec-summary-box {
  padding: 14px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
}
.rec-summary-msg {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
}
.rec-summary-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-top: 8px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.rec-diff-days-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}
.rec-heal-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px dashed var(--dmp-border);
}
.rec-tree-label {
  display: inline-flex;
  align-items: center;
}
.rec-diff-compare {
  font-size: 12px;
  font-family: ui-monospace, monospace;
}
.rec-diff-line {
  line-height: 1.6;
}
.rec-diff-col {
  font-weight: 600;
  color: var(--dmp-text);
}
.rec-val-src {
  color: #165dff;
}
.rec-val-tgt {
  color: #f53f3f;
}
.rec-empty {
  padding: 36px 0;
  text-align: center;
  color: var(--dmp-text-secondary);
  font-size: 13px;
}
</style>
