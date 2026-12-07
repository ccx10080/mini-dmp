<template>
  <div class="security-page">
    <!-- 顶部 4 个安全态势 KPI 卡片 -->
    <div class="sec-kpi-grid">
      <div class="sec-kpi-card">
        <div class="sec-kpi-label">行级权限策略 (RLS)</div>
        <div class="sec-kpi-val is-blue">{{ rlsPolicies.length }}</div>
        <div class="sec-kpi-sub">覆盖 {{ rlsModelCount }} 个语义数据模型</div>
      </div>
      <div class="sec-kpi-card">
        <div class="sec-kpi-label">列级脱敏策略 (CLS)</div>
        <div class="sec-kpi-val is-orange">{{ clsPolicies.length }}</div>
        <div class="sec-kpi-sub">支持分级脱敏 & 指定物理列脱敏</div>
      </div>
      <div class="sec-kpi-card">
        <div class="sec-kpi-label">受控业务角色数</div>
        <div class="sec-kpi-val is-purple">{{ uniqueRoles.length }}</div>
        <div class="sec-kpi-sub">{{ uniqueRoles.slice(0, 3).join(' / ') || '暂无角色' }}</div>
      </div>
      <div class="sec-kpi-card">
        <div class="sec-kpi-label">高敏 (L3 / L4) 规则</div>
        <div class="sec-kpi-val is-green">{{ highSensitivityCount }}</div>
        <div class="sec-kpi-sub">查询编译期动态注入 SQL 生效</div>
      </div>
    </div>

    <div class="dmp-card">
      <a-tabs v-model:active-key="activeTab" type="rounded">
        <!-- Tab 1: 行级权限策略 (RLS) -->
        <a-tab-pane key="rls" title="行级权限策略 (RLS)">
          <div class="sec-toolbar">
            <a-space wrap size="small">
              <a-select
                v-model="rlsFilterModel"
                size="small"
                allow-clear
                style="width: 210px"
                placeholder="按数据模型筛选"
              >
                <a-option v-for="m in modelOptions" :key="m.model_code" :value="m.model_code">
                  {{ m.model_name || m.model_code }}
                </a-option>
              </a-select>
              <a-input
                v-model="rlsKeyword"
                size="small"
                allow-clear
                style="width: 200px"
                placeholder="搜索策略名 / 角色 / 谓词"
              />
              <a-button size="small" :loading="loading" @click="loadAll">刷新</a-button>
            </a-space>
            <a-button type="primary" size="small" @click="openRlsModal">
              <template #icon><icon-plus /></template>
              新增 RLS 策略
            </a-button>
          </div>

          <a-table
            :data="filteredRls"
            :loading="loading"
            :pagination="{ pageSize: 8 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="策略名称" data-index="policy_name" :width="190">
                <template #cell="{ record }">
                  <span class="sec-mono" style="font-weight: 600">{{ record.policy_name }}</span>
                </template>
              </a-table-column>
              <a-table-column title="数据模型" data-index="model_code" :width="160">
                <template #cell="{ record }">
                  <a-tag size="small" color="cyan">{{ record.model_code }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="适用角色" data-index="role_code" :width="150">
                <template #cell="{ record }">
                  <a-tag color="arcoblue" bordered size="small">{{ record.role_code }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="动态过滤谓词 (WHERE 注入)">
                <template #cell="{ record }">
                  <code class="sec-expr">{{ record.filter_expr }}</code>
                </template>
              </a-table-column>
              <a-table-column title="优先级" data-index="priority" :width="80" />
              <a-table-column title="操作" :width="150" fixed="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="outline" @click="jumpToSandbox(record.role_code, record.model_code)">
                      演练
                    </a-button>
                    <a-popconfirm content="确认删除该行级权限策略？" @ok="removeRls(record.id)">
                      <a-button size="mini" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </a-tab-pane>

        <!-- Tab 2: 列级脱敏策略 (CLS) -->
        <a-tab-pane key="cls" title="列级脱敏策略 (CLS)">
          <div class="sec-toolbar">
            <a-space wrap size="small">
              <a-select
                v-model="clsFilterLevel"
                size="small"
                allow-clear
                style="width: 150px"
                placeholder="按敏感分级筛选"
              >
                <a-option value="L1">L1（公开）</a-option>
                <a-option value="L2">L2（内部）</a-option>
                <a-option value="L3">L3（敏感）</a-option>
                <a-option value="L4">L4（机密）</a-option>
                <a-option value="COLUMN">指定物理列</a-option>
              </a-select>
              <a-input
                v-model="clsKeyword"
                size="small"
                allow-clear
                style="width: 200px"
                placeholder="搜索策略名 / 角色 / 脱敏方式"
              />
              <a-button size="small" :loading="loading" @click="loadAll">刷新</a-button>
            </a-space>
            <a-button type="primary" size="small" @click="openClsModal">
              <template #icon><icon-plus /></template>
              新增 CLS 策略
            </a-button>
          </div>

          <a-table
            :data="filteredCls"
            :loading="loading"
            :pagination="{ pageSize: 8 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="策略名称" data-index="policy_name" :width="190">
                <template #cell="{ record }">
                  <span class="sec-mono" style="font-weight: 600">{{ record.policy_name }}</span>
                </template>
              </a-table-column>
              <a-table-column title="作用范围" :width="140">
                <template #cell="{ record }">
                  <a-tag v-if="record.target_level" :color="levelColor(record.target_level)" bordered size="small">
                    {{ record.target_level }} 敏感级
                  </a-tag>
                  <a-tag v-else color="gray" bordered size="small">列 ID #{{ record.column_id }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="适用角色" data-index="role_code" :width="150">
                <template #cell="{ record }">
                  <a-tag color="purple" bordered size="small">{{ record.role_code }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="脱敏方式" data-index="mask_strategy" :width="145">
                <template #cell="{ record }">
                  <a-tag color="orange" size="small">{{ record.mask_strategy }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="脱敏效果示意 / 自定义表达式">
                <template #cell="{ record }">
                  <span v-if="record.mask_strategy === 'CUSTOM'" class="sec-mono">{{ record.mask_expr }}</span>
                  <span v-else class="sec-preview-text">{{ strategySample(record.mask_strategy) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="操作" :width="150" fixed="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="outline" @click="jumpToSandbox(record.role_code)">
                      演练
                    </a-button>
                    <a-popconfirm content="确认删除该列级脱敏策略？" @ok="removeCls(record.id)">
                      <a-button size="mini" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </a-tab-pane>

        <!-- Tab 3: 策略生效演练沙箱 -->
        <a-tab-pane key="sandbox" title="策略生效演练沙箱">
          <div class="sec-sandbox-bar">
            <a-space wrap size="small">
              <span class="sec-label">模型</span>
              <a-select v-model="sandboxForm.modelCode" size="small" style="width: 190px">
                <a-option v-for="m in modelOptions" :key="m.model_code" :value="m.model_code">
                  {{ m.model_name || m.model_code }}
                </a-option>
              </a-select>

              <span class="sec-label">模拟角色 (X-User-Role)</span>
              <a-select
                v-model="sandboxForm.roleCode"
                size="small"
                allow-create
                allow-search
                style="width: 180px"
                placeholder="选择或输入角色"
              >
                <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
              </a-select>

              <span class="sec-label">区域属性 (X-User-Region)</span>
              <a-select
                v-model="sandboxForm.region"
                size="small"
                allow-create
                allow-clear
                style="width: 130px"
                placeholder="如 华东"
              >
                <a-option value="华东">华东</a-option>
                <a-option value="华北">华北</a-option>
                <a-option value="华南">华南</a-option>
                <a-option value="西南">西南</a-option>
              </a-select>

              <a-button type="primary" size="small" :loading="simulating" @click="runSandbox">
                对比演练（无限制 vs 模拟角色）
              </a-button>
            </a-space>
          </div>

          <div v-if="sandboxResult" class="sec-sandbox-res">
            <a-row :gutter="14">
              <a-col :span="12">
                <div class="sec-sim-card">
                  <div class="sec-sim-head">
                    <span>基线查询（无安全限制）</span>
                    <a-tag color="gray" size="small">返回 {{ sandboxResult.baselineRows.length }} 行</a-tag>
                  </div>
                  <a-table
                    :data="sandboxResult.baselineRows"
                    :pagination="false"
                    size="mini"
                    :bordered="{ wrapper: true, cell: false }"
                    :scroll="{ x: '100%' }"
                  >
                    <template #columns>
                      <a-table-column
                        v-for="col in sandboxResult.columns"
                        :key="'b_' + col"
                        :title="col"
                        :data-index="col"
                      />
                    </template>
                  </a-table>
                  <div v-if="sandboxResult.baselineSql" class="sec-sql-box">
                    <div class="sec-sql-title">基线 SQL</div>
                    <pre>{{ sandboxResult.baselineSql }}</pre>
                  </div>
                </div>
              </a-col>

              <a-col :span="12">
                <div class="sec-sim-card is-controlled">
                  <div class="sec-sim-head">
                    <span>
                      受控角色：<strong class="is-blue">{{ sandboxForm.roleCode }}</strong>
                      <span v-if="sandboxForm.region" class="sec-kpi-sub">（region={{ sandboxForm.region }}）</span>
                    </span>
                    <a-tag
                      :color="sandboxResult.controlledRows.length < sandboxResult.baselineRows.length ? 'green' : 'arcoblue'"
                      size="small"
                    >
                      返回 {{ sandboxResult.controlledRows.length }} 行
                    </a-tag>
                  </div>
                  <a-table
                    :data="sandboxResult.controlledRows"
                    :pagination="false"
                    size="mini"
                    :bordered="{ wrapper: true, cell: false }"
                    :scroll="{ x: '100%' }"
                  >
                    <template #columns>
                      <a-table-column
                        v-for="col in sandboxResult.columns"
                        :key="'c_' + col"
                        :title="col"
                        :data-index="col"
                      />
                    </template>
                  </a-table>
                  <div v-if="sandboxResult.controlledSql" class="sec-sql-box">
                    <div class="sec-sql-title">安全改写后 SQL（已注入 RLS / CLS）</div>
                    <pre>{{ sandboxResult.controlledSql }}</pre>
                  </div>
                </div>
              </a-col>
            </a-row>
          </div>

          <div v-else class="sec-empty">
            选择模型、模拟角色与区域属性后点击「对比演练」，即可实时查看行级过滤与列级脱敏的前后对比结果与改写 SQL。
          </div>
        </a-tab-pane>
      </a-tabs>
    </div>

    <!-- 新增 RLS 策略弹窗 -->
    <a-modal v-model:visible="rlsModal" title="新增行级权限策略（RLS）" :width="560" :ok-loading="saving" @ok="submitRls">
      <a-form :model="rlsForm" layout="vertical" size="small">
        <div class="sec-tpl-bar">
          <span class="sec-kpi-sub">常用谓词模板：</span>
          <a-space size="mini" wrap>
            <a-button size="mini" @click="applyRlsTpl('REGION')">按用户区域动态隔离</a-button>
            <a-button size="mini" @click="applyRlsTpl('EAST')">仅限华东大区</a-button>
            <a-button size="mini" @click="applyRlsTpl('CHANNEL')">仅限 APP 渠道</a-button>
          </a-space>
        </div>

        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="策略名称" required>
              <a-input v-model="rlsForm.policyName" placeholder="如 rls_regional_mgr_region" />
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="优先级（越小越先）">
              <a-input-number v-model="rlsForm.priority" :min="1" :max="999" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="数据模型" required>
              <a-select v-model="rlsForm.modelCode" allow-create allow-search>
                <a-option v-for="m in modelOptions" :key="m.model_code" :value="m.model_code">
                  {{ m.model_name || m.model_code }} ({{ m.model_code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="适用角色" required>
              <a-select v-model="rlsForm.roleCode" allow-create allow-search placeholder="选择或输入角色">
                <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="动态过滤谓词（支持 {{user.region}} 等上下文占位符）" required>
          <a-textarea
            v-model="rlsForm.filterExpr"
            :auto-size="{ minRows: 2, maxRows: 4 }"
            placeholder="d_store.region_name = '{{user.region}}'"
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 新增 CLS 策略弹窗 -->
    <a-modal v-model:visible="clsModal" title="新增列级脱敏策略（CLS）" :width="600" :ok-loading="saving" @ok="submitCls">
      <a-form :model="clsForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="策略名称" required>
              <a-input v-model="clsForm.policyName" placeholder="如 cls_analyst_l3_mask" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="适用角色" required>
              <a-select v-model="clsForm.roleCode" allow-create allow-search placeholder="选择或输入角色">
                <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="策略绑定方式">
          <a-radio-group v-model="clsBindMode" type="button" size="small">
            <a-radio value="LEVEL">按字段敏感分级（全局生效）</a-radio>
            <a-radio value="COLUMN">按指定物理列</a-radio>
          </a-radio-group>
        </a-form-item>

        <a-form-item v-if="clsBindMode === 'LEVEL'" label="目标敏感分级" required>
          <a-select v-model="clsForm.targetLevel">
            <a-option value="L1">L1（公开）</a-option>
            <a-option value="L2">L2（内部）</a-option>
            <a-option value="L3">L3（敏感）</a-option>
            <a-option value="L4">L4（机密）</a-option>
          </a-select>
        </a-form-item>

        <a-row v-else :gutter="12">
          <a-col :span="12">
            <a-form-item label="选择资产表" required>
              <a-select v-model="clsSelectedTableId" placeholder="先选择表" @change="loadTableColumns">
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="选择物理列" required>
              <a-select v-model="clsForm.columnId" placeholder="选择列">
                <a-option v-for="c in tableColumnOptions" :key="c.id" :value="c.id">
                  {{ c.column_name }} ({{ c.security_level || 'L1' }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="脱敏算法" required>
          <a-select v-model="clsForm.maskStrategy">
            <a-option value="MASK_ALL">MASK_ALL（首字保留掩码）</a-option>
            <a-option value="MASK_PHONE">MASK_PHONE（手机号中间 4 位掩码）</a-option>
            <a-option value="MASK_IDCARD">MASK_IDCARD（身份证中间 10 位掩码）</a-option>
            <a-option value="HASH_SHA256">HASH_SHA256（不可逆 SHA-256 哈希）</a-option>
            <a-option value="NULLIFY">NULLIFY（置空 NULL）</a-option>
            <a-option value="CUSTOM">CUSTOM（自定义 SQL 脱敏表达式）</a-option>
            <a-option value="NONE">NONE（白名单放行不脱敏）</a-option>
          </a-select>
        </a-form-item>

        <a-form-item v-if="clsForm.maskStrategy === 'CUSTOM'" label="自定义脱敏 SQL（用 {{col}} 代表原列）" required>
          <a-input v-model="clsForm.maskExpr" placeholder="CONCAT(LEFT({{col}}, 2), '****')" />
        </a-form-item>

        <div class="sec-mask-preview-box">
          <span class="sec-kpi-sub">脱敏效果实时示意：</span>
          <span class="sec-mono">{{ strategySample(clsForm.maskStrategy) }}</span>
        </div>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const activeTab = ref('rls');
const loading = ref(false);
const saving = ref(false);
const simulating = ref(false);

const rlsPolicies = ref<any[]>([]);
const clsPolicies = ref<any[]>([]);
const modelOptions = ref<any[]>([]);
const tableOptions = ref<Array<{ id: number; layer: string; fullName: string }>>([]);
const tableColumnOptions = ref<any[]>([]);

const rlsFilterModel = ref<string | undefined>(undefined);
const rlsKeyword = ref('');
const clsFilterLevel = ref<string | undefined>(undefined);
const clsKeyword = ref('');

const rlsModal = ref(false);
const rlsForm = reactive({
  policyName: '',
  modelCode: 'sm_trade_order',
  roleCode: 'regional_manager',
  filterExpr: "d_store.region_name = '{{user.region}}'",
  priority: 50,
});

const clsModal = ref(false);
const clsBindMode = ref<'LEVEL' | 'COLUMN'>('LEVEL');
const clsSelectedTableId = ref<number | undefined>(undefined);
const clsForm = reactive({
  policyName: '',
  targetLevel: 'L3',
  columnId: undefined as number | undefined,
  roleCode: 'guest',
  maskStrategy: 'MASK_ALL',
  maskExpr: '',
});

const sandboxForm = reactive({
  modelCode: 'sm_trade_order',
  roleCode: 'regional_manager',
  region: '华东',
});
const sandboxResult = ref<{
  columns: string[];
  baselineRows: any[];
  controlledRows: any[];
  baselineSql: string;
  controlledSql: string;
} | null>(null);

const rlsModelCount = computed(() => new Set(rlsPolicies.value.map((p) => p.model_code)).size);
const uniqueRoles = computed(() => {
  const s = new Set<string>();
  rlsPolicies.value.forEach((p) => p.role_code && s.add(p.role_code));
  clsPolicies.value.forEach((p) => p.role_code && s.add(p.role_code));
  return Array.from(s);
});
const highSensitivityCount = computed(() =>
  clsPolicies.value.filter((p) => p.target_level === 'L3' || p.target_level === 'L4').length
);

const rolePresetOptions = computed(() => {
  const defaults = ['regional_manager', 'analyst', 'guest', 'finance_auditor', 'admin'];
  return Array.from(new Set([...uniqueRoles.value, ...defaults]));
});

const filteredRls = computed(() => {
  const kw = rlsKeyword.value.trim().toLowerCase();
  return rlsPolicies.value.filter((p) => {
    if (rlsFilterModel.value && p.model_code !== rlsFilterModel.value) return false;
    if (!kw) return true;
    return (
      String(p.policy_name || '').toLowerCase().includes(kw) ||
      String(p.role_code || '').toLowerCase().includes(kw) ||
      String(p.filter_expr || '').toLowerCase().includes(kw)
    );
  });
});

const filteredCls = computed(() => {
  const kw = clsKeyword.value.trim().toLowerCase();
  return clsPolicies.value.filter((p) => {
    if (clsFilterLevel.value) {
      if (clsFilterLevel.value === 'COLUMN' && p.target_level) return false;
      if (clsFilterLevel.value !== 'COLUMN' && p.target_level !== clsFilterLevel.value) return false;
    }
    if (!kw) return true;
    return (
      String(p.policy_name || '').toLowerCase().includes(kw) ||
      String(p.role_code || '').toLowerCase().includes(kw) ||
      String(p.mask_strategy || '').toLowerCase().includes(kw)
    );
  });
});

function levelColor(lv: string) {
  if (lv === 'L4') return 'red';
  if (lv === 'L3') return 'orangered';
  if (lv === 'L2') return 'gold';
  return 'green';
}

function strategySample(strategy: string) {
  switch ((strategy || '').toUpperCase()) {
    case 'MASK_ALL':
      return '上海静安旗舰店 → 上***';
    case 'MASK_PHONE':
      return '13812345678 → 138****5678';
    case 'MASK_IDCARD':
      return '310101199001011234 → 3101**********1234';
    case 'HASH_SHA256':
      return 'user_001 → 9f86d081884c7d65...';
    case 'NULLIFY':
      return '任意明文 → NULL';
    case 'NONE':
      return '原样明文返回（白名单放行）';
    case 'CUSTOM':
      return '按自定义 SQL 表达式动态改写';
    default:
      return '-';
  }
}

function applyRlsTpl(type: 'REGION' | 'EAST' | 'CHANNEL') {
  const suffix = Date.now() % 1000;
  if (type === 'REGION') {
    rlsForm.policyName = `rls_region_dyn_${suffix}`;
    rlsForm.roleCode = 'regional_manager';
    rlsForm.filterExpr = "d_store.region_name = '{{user.region}}'";
  } else if (type === 'EAST') {
    rlsForm.policyName = `rls_east_only_${suffix}`;
    rlsForm.roleCode = 'east_analyst';
    rlsForm.filterExpr = "d_store.region_name = '华东'";
  } else {
    rlsForm.policyName = `rls_app_channel_${suffix}`;
    rlsForm.roleCode = 'app_ops';
    rlsForm.filterExpr = "f.channel_code = 'APP'";
  }
}

function openRlsModal() {
  Object.assign(rlsForm, {
    policyName: `rls_policy_${Date.now() % 1000}`,
    modelCode: modelOptions.value[0]?.model_code || 'sm_trade_order',
    roleCode: 'regional_manager',
    filterExpr: "d_store.region_name = '{{user.region}}'",
    priority: 50,
  });
  rlsModal.value = true;
}

function openClsModal() {
  clsBindMode.value = 'LEVEL';
  clsSelectedTableId.value = undefined;
  tableColumnOptions.value = [];
  Object.assign(clsForm, {
    policyName: `cls_policy_${Date.now() % 1000}`,
    targetLevel: 'L3',
    columnId: undefined,
    roleCode: 'guest',
    maskStrategy: 'MASK_ALL',
    maskExpr: '',
  });
  clsModal.value = true;
}

async function loadTableColumns() {
  clsForm.columnId = undefined;
  if (!clsSelectedTableId.value) {
    tableColumnOptions.value = [];
    return;
  }
  try {
    const res = await dmpApi.listColumns(clsSelectedTableId.value);
    tableColumnOptions.value = res.items || [];
  } catch {
    tableColumnOptions.value = [];
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [rls, cls, models, tables] = await Promise.all([
      dmpApi.listRlsPolicies(),
      dmpApi.listClsPolicies(),
      dmpApi.listDataModels(),
      dmpApi.listTables(),
    ]);
    rlsPolicies.value = rls.items || [];
    clsPolicies.value = cls.items || [];
    modelOptions.value = models.items || [];
    tableOptions.value = (tables.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
    if (modelOptions.value.length && !modelOptions.value.some((m) => m.model_code === sandboxForm.modelCode)) {
      sandboxForm.modelCode = modelOptions.value[0].model_code;
    }
  } catch (e: any) {
    Message.error(e.message || '加载安全策略失败');
  } finally {
    loading.value = false;
  }
}

async function submitRls() {
  if (!rlsForm.policyName.trim() || !rlsForm.roleCode.trim() || !rlsForm.filterExpr.trim()) {
    Message.warning('请完整填写策略名称、角色与过滤谓词');
    return;
  }
  saving.value = true;
  try {
    await dmpApi.createRlsPolicy({ ...rlsForm });
    Message.success('RLS 策略已保存');
    rlsModal.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '保存失败');
  } finally {
    saving.value = false;
  }
}

async function removeRls(id: number) {
  try {
    await dmpApi.deleteRlsPolicy(id);
    Message.success('已删除 RLS 策略');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

async function submitCls() {
  if (!clsForm.policyName.trim() || !clsForm.roleCode.trim()) {
    Message.warning('请填写策略名称与适用角色');
    return;
  }
  if (clsBindMode.value === 'COLUMN' && !clsForm.columnId) {
    Message.warning('请选择要脱敏的物理列');
    return;
  }
  saving.value = true;
  try {
    const payload: any = {
      policyName: clsForm.policyName,
      roleCode: clsForm.roleCode,
      maskStrategy: clsForm.maskStrategy,
      maskExpr: clsForm.maskStrategy === 'CUSTOM' ? clsForm.maskExpr : null,
      targetLevel: clsBindMode.value === 'LEVEL' ? clsForm.targetLevel : null,
      columnId: clsBindMode.value === 'COLUMN' ? clsForm.columnId : null,
    };
    await dmpApi.createClsPolicy(payload);
    Message.success('CLS 脱敏策略已保存');
    clsModal.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '保存失败');
  } finally {
    saving.value = false;
  }
}

async function removeCls(id: number) {
  try {
    await dmpApi.deleteClsPolicy(id);
    Message.success('已删除 CLS 策略');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

function jumpToSandbox(roleCode: string, modelCode?: string) {
  sandboxForm.roleCode = roleCode;
  if (modelCode) sandboxForm.modelCode = modelCode;
  activeTab.value = 'sandbox';
  runSandbox();
}

async function runSandbox() {
  simulating.value = true;
  try {
    const metricRes = await dmpApi.listMetrics(sandboxForm.modelCode);
    const metrics = (metricRes.items || []).slice(0, 1).map((m: any) => m.metric_code);
    if (!metrics.length) {
      Message.warning('该数据模型下暂无已发布指标，无法执行演练');
      return;
    }
    const model = modelOptions.value.find((m) => m.model_code === sandboxForm.modelCode);
    const dims: string[] = (model?.dimensions || []).slice(0, 2).map((d: any) => d.dim_code || d.code).filter(Boolean);
    const body = {
      modelCode: sandboxForm.modelCode,
      metrics,
      dimensions: dims.length ? dims : ['region_name', 'store_name'],
      limit: 10,
      bypassCache: true,
    };
    const roleHeaders: Record<string, string> = {};
    if (sandboxForm.roleCode) roleHeaders['X-User-Role'] = encodeURIComponent(sandboxForm.roleCode);
    if (sandboxForm.region) roleHeaders['X-User-Region'] = encodeURIComponent(sandboxForm.region);

    const [baseRes, ctrlRes] = await Promise.all([
      dmpApi.queryMetrics(body),
      dmpApi.queryMetrics(body, roleHeaders),
    ]);
    const baseRows = baseRes.rows || [];
    const ctrlRows = ctrlRes.rows || [];
    const colSet = new Set<string>();
    if (baseRows.length) Object.keys(baseRows[0]).forEach((k) => colSet.add(k));
    if (ctrlRows.length) Object.keys(ctrlRows[0]).forEach((k) => colSet.add(k));

    sandboxResult.value = {
      columns: Array.from(colSet),
      baselineRows: baseRows,
      controlledRows: ctrlRows,
      baselineSql: baseRes.meta?.compiledSql || baseRes.meta?.sql || '',
      controlledSql: ctrlRes.meta?.compiledSql || ctrlRes.meta?.sql || '',
    };
  } catch (e: any) {
    Message.error(e.message || '策略演练失败');
  } finally {
    simulating.value = false;
  }
}

onMounted(loadAll);
</script>

<style scoped>
.sec-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.sec-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.sec-kpi-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.sec-kpi-val {
  font-size: 22px;
  font-weight: 700;
  margin: 4px 0 2px;
  color: var(--dmp-text);
}
.sec-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.is-blue { color: #165dff; }
.is-orange { color: #ff7d00; }
.is-purple { color: #722ed1; }
.is-green { color: #00b42a; }

.sec-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin: 8px 0 12px;
}
.sec-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.sec-expr {
  font-family: ui-monospace, monospace;
  font-size: 12px;
  padding: 2px 6px;
  border-radius: 4px;
  background: var(--dmp-bg);
  color: #165dff;
}
.sec-preview-text {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.sec-tpl-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px dashed var(--dmp-border);
}
.sec-mask-preview-box {
  padding: 8px 12px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  gap: 8px;
}
.sec-sandbox-bar {
  margin: 8px 0 14px;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.sec-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.sec-sim-card {
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  padding: 12px;
  background: var(--dmp-surface);
}
.sec-sim-card.is-controlled {
  border-color: rgba(22, 93, 255, 0.4);
}
.sec-sim-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  font-size: 13px;
  font-weight: 600;
}
.sec-sql-box {
  margin-top: 10px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.sec-sql-title {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  margin-bottom: 4px;
}
.sec-sql-box pre {
  margin: 0;
  font-family: ui-monospace, monospace;
  font-size: 11.5px;
  white-space: pre-wrap;
  word-break: break-all;
  color: var(--dmp-text);
}
.sec-empty {
  padding: 40px 0;
  text-align: center;
  color: var(--dmp-text-secondary);
  font-size: 13px;
}
</style>
