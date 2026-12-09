<template>
  <div>
    <!-- 顶部指标概览 KPI -->
    <a-row :gutter="14" style="margin-bottom: 16px">
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">指标总数</div>
            <div class="dmp-kpi-value">{{ metrics.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(22, 93, 255, 0.1); color: #165dff">
            <icon-bar-chart />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">原子指标 (ATOMIC)</div>
            <div class="dmp-kpi-value" style="color: #165dff">{{ atomicCount }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(15, 198, 194, 0.12); color: #0fc6c2">
            <icon-layers />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">派生 / 复合指标</div>
            <div class="dmp-kpi-value" style="color: #722ed1">{{ derivedCompositeCount }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(114, 46, 209, 0.1); color: #722ed1">
            <icon-relation />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">已发布 / 草稿与下线</div>
            <div class="dmp-kpi-value" style="color: #00b42a">{{ publishedCount }} / {{ metrics.length - publishedCount }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(0, 180, 42, 0.1); color: #00b42a">
            <icon-check-circle />
          </div>
        </div>
      </a-col>
    </a-row>

    <!-- 主列表卡片 -->
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px; flex-wrap: wrap; gap: 10px">
        <a-space wrap>
          <a-input-search
            v-model="keyword"
            size="small"
            placeholder="搜索指标编码、名称、公式或口径..."
            style="width: 240px"
            allow-clear
          />
          <a-select v-model="modelFilter" size="small" placeholder="全部模型" allow-clear style="width: 155px">
            <a-option v-for="m in models" :key="m.model_code" :value="m.model_code">
              {{ m.model_name || m.model_code }}
            </a-option>
          </a-select>
          <a-select v-model="typeFilter" size="small" placeholder="全部类型" allow-clear style="width: 118px">
            <a-option value="ATOMIC">原子指标</a-option>
            <a-option value="DERIVED">派生指标</a-option>
            <a-option value="COMPOSITE">复合指标</a-option>
          </a-select>
          <a-select v-model="statusFilter" size="small" placeholder="全部状态" allow-clear style="width: 112px">
            <a-option value="published">已发布</a-option>
            <a-option value="draft">草稿</a-option>
            <a-option value="deprecated">已下线</a-option>
          </a-select>
          <a-button size="small" @click="loadAll">刷新</a-button>
        </a-space>
        <a-space>
          <a-button size="small" :loading="reloading" @click="reloadYaml">YAML 热加载</a-button>
          <a-button type="primary" size="small" @click="openEditModal(null)">
            <template #icon><icon-plus /></template>
            新建指标
          </a-button>
        </a-space>
      </div>

      <a-table
        :data="filteredMetrics"
        :loading="loading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="指标名称 / 编码" :width="200">
            <template #cell="{ record }">
              <div class="metric-name-link" @click="openDetailDrawer(record)">{{ record.metric_name }}</div>
              <div style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                <code>{{ record.metric_code }}</code>
                <span v-if="record.unit" style="margin-left: 6px">· {{ record.unit }}</span>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="类型" :width="96">
            <template #cell="{ record }">
              <a-tag :color="typeColor(record.metric_type)" size="small" bordered>
                {{ typeLabel(record.metric_type) }}
              </a-tag>
            </template>
          </a-table-column>

          <a-table-column title="所属模型" :width="145">
            <template #cell="{ record }">
              <a-tag color="arcoblue" size="small" bordered>{{ record.model_code }}</a-tag>
            </template>
          </a-table-column>

          <a-table-column title="SQL 公式" :ellipsis="true" :tooltip="true">
            <template #cell="{ record }">
              <code style="font-size: 11.5px">{{ record.formula_expr || '-' }}</code>
            </template>
          </a-table-column>

          <a-table-column title="状态 / 版本" :width="120">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-tag :color="statusColor(record.status)" size="small" bordered>
                  {{ statusLabel(record.status) }}
                </a-tag>
                <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">v{{ record.current_version || 1 }}</span>
              </a-space>
            </template>
          </a-table-column>

          <a-table-column title="负责人" :width="115">
            <template #cell="{ record }">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                {{ record.biz_owner || record.tech_owner || '-' }}
              </span>
            </template>
          </a-table-column>

          <a-table-column title="操作" :width="190">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="mini" type="outline" @click="openDetailDrawer(record)">详情</a-button>
                <a-button size="mini" @click="openEditModal(record)">编辑</a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="openVersions(record)">版本历史</a-doption>
                    <a-doption @click="cloneMetric(record)">克隆指标</a-doption>
                    <a-doption
                      v-if="record.status === 'published'"
                      style="color: #ff7d00"
                      @click="changeStatus(record.metric_code, 'deprecated')"
                    >
                      下线指标
                    </a-doption>
                    <a-doption
                      v-else
                      style="color: #00b42a"
                      @click="changeStatus(record.metric_code, 'published')"
                    >
                      发布指标
                    </a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 新建 / 编辑指标弹窗（全字段 + 智能公式向导 + 实时试算校验） -->
    <a-modal
      v-model:visible="modalVisible"
      :title="isEdit ? `编辑指标 · ${metricForm.metricCode}` : '新建指标（自动生成版本快照）'"
      :width="760"
      :footer="false"
    >
      <a-form :model="metricForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="指标编码" required>
              <a-input v-model="metricForm.metricCode" :disabled="isEdit" placeholder="如 gross_profit" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="指标名称" required>
              <a-input v-model="metricForm.metricName" placeholder="如 毛利额" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="指标类型" required>
              <a-select v-model="metricForm.metricType">
                <a-option value="ATOMIC">ATOMIC · 原子指标</a-option>
                <a-option value="DERIVED">DERIVED · 派生指标</a-option>
                <a-option value="COMPOSITE">COMPOSITE · 复合指标</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item label="所属数据模型（自动加载事实表字段）" required>
              <a-select v-model="metricForm.modelCode" allow-search @change="onFormModelChange">
                <a-option v-for="m in models" :key="m.model_code" :value="m.model_code">
                  {{ m.model_name }} ({{ m.model_code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="聚合方式">
              <a-select v-model="metricForm.aggType">
                <a-option value="SUM">SUM</a-option>
                <a-option value="COUNT">COUNT</a-option>
                <a-option value="COUNT_DISTINCT">COUNT DISTINCT</a-option>
                <a-option value="AVG">AVG</a-option>
                <a-option value="MAX">MAX</a-option>
                <a-option value="MIN">MIN</a-option>
                <a-option value="EXPR">EXPR (自定义)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="单位">
              <a-input v-model="metricForm.unit" placeholder="元 / 笔 / %" />
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="状态">
              <a-select v-model="metricForm.status">
                <a-option value="published">已发布</a-option>
                <a-option value="draft">草稿</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <!-- 智能公式向导 -->
        <div class="formula-helper">
          <div v-if="metricForm.metricType === 'ATOMIC'">
            <div class="helper-title">快捷点击事实表字段生成聚合公式（当前聚合：{{ metricForm.aggType }}）：</div>
            <a-space wrap size="mini">
              <a-tag
                v-for="col in formFactColumns"
                :key="col.name"
                size="small"
                color="arcoblue"
                style="cursor: pointer"
                @click="applyAtomicField(col.name)"
              >
                t.{{ col.name }} ({{ col.type }})
              </a-tag>
              <span v-if="!formFactColumns.length" style="font-size: 11.5px; opacity: 0.65">未探测到事实表字段</span>
            </a-space>
          </div>

          <div v-else-if="metricForm.metricType === 'DERIVED'">
            <div class="helper-title">派生指标生成器（基准原子指标 + 业务限定条件）：</div>
            <a-row :gutter="8" align="center">
              <a-col :span="9">
                <a-select v-model="derivedHelper.baseMetric" size="mini" placeholder="选择基准原子指标">
                  <a-option v-for="m in atomicMetricsInModel" :key="m.metric_code" :value="m.metric_code">
                    {{ m.metric_name }} ({{ m.metric_code }})
                  </a-option>
                </a-select>
              </a-col>
              <a-col :span="11">
                <a-input v-model="derivedHelper.condition" size="mini" placeholder="限定条件，如 t.channel_code = 'IOS'" />
              </a-col>
              <a-col :span="4">
                <a-button size="mini" type="outline" long @click="generateDerivedFormula">生成公式</a-button>
              </a-col>
            </a-row>
          </div>

          <div v-else>
            <div class="helper-title">复合指标防除零比率生成器（分子 / 分母）：</div>
            <a-row :gutter="8" align="center">
              <a-col :span="9">
                <a-select v-model="compositeHelper.numerator" size="mini" placeholder="分子指标">
                  <a-option v-for="m in atomicMetricsInModel" :key="m.metric_code" :value="m.metric_code">
                    {{ m.metric_name }} ({{ m.metric_code }})
                  </a-option>
                </a-select>
              </a-col>
              <a-col :span="2" style="text-align: center; font-weight: 700">÷</a-col>
              <a-col :span="9">
                <a-select v-model="compositeHelper.denominator" size="mini" placeholder="分母指标">
                  <a-option v-for="m in atomicMetricsInModel" :key="m.metric_code" :value="m.metric_code">
                    {{ m.metric_name }} ({{ m.metric_code }})
                  </a-option>
                </a-select>
              </a-col>
              <a-col :span="4">
                <a-button size="mini" type="outline" long @click="generateCompositeFormula">生成公式</a-button>
              </a-col>
            </a-row>
          </div>
        </div>

        <a-form-item label="SQL 计算公式 (formulaExpr)" required>
          <a-textarea
            v-model="metricForm.formulaExpr"
            :auto-size="{ minRows: 2, maxRows: 5 }"
            placeholder="例如：SUM(t.pay_amt)"
            style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
          />
        </a-form-item>

        <a-alert
          v-if="trialResult"
          :type="trialResult.ok ? 'success' : 'error'"
          style="margin-bottom: 12px"
        >
          <template v-if="trialResult.ok">
            公式试算通过：当前全量汇总值 = <b>{{ trialResult.value }}</b> {{ metricForm.unit }}（DuckDB 耗时 {{ trialResult.durationMs }} ms）
          </template>
          <template v-else>
            公式试算失败：{{ trialResult.error }}
          </template>
        </a-alert>

        <a-form-item label="业务口径说明">
          <a-textarea v-model="metricForm.bizCaliber" :auto-size="{ minRows: 2, maxRows: 3 }" placeholder="供业务与 BI 用户悬浮查看的标准口径说明" />
        </a-form-item>

        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="业务负责人">
              <a-input v-model="metricForm.bizOwner" placeholder="biz_ops" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="技术负责人">
              <a-input v-model="metricForm.techOwner" placeholder="data_team" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="数值格式">
              <a-input v-model="metricForm.formatPattern" placeholder="#,##0.00" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="变更日志">
              <a-input v-model="metricForm.changeLog" placeholder="版本变更说明" />
            </a-form-item>
          </a-col>
        </a-row>

        <div class="modal-footer-bar">
          <a-button size="small" :loading="trialLoading" @click="runFormulaTrial">
            <template #icon><icon-play-arrow /></template>
            公式试算校验
          </a-button>
          <a-space>
            <a-button size="small" @click="modalVisible = false">取消</a-button>
            <a-button type="primary" size="small" :loading="saving" @click="submitMetric">
              {{ isEdit ? '保存新版本' : '确认创建' }}
            </a-button>
          </a-space>
        </div>
      </a-form>
    </a-modal>

    <!-- 指标详情抽屉（实时汇总值 + 按日趋势微图 + 口径与 DWS 加速覆盖） -->
    <a-drawer
      v-model:visible="detailVisible"
      :title="`指标详情 · ${detailMetric?.metric_name || ''} (${detailMetric?.metric_code || ''})`"
      :width="640"
      :footer="false"
    >
      <template v-if="detailMetric">
        <!-- 实时数值与快捷下钻 -->
        <div class="detail-hero">
          <div>
            <div style="font-size: 12px; color: var(--dmp-text-secondary)">当前全量实时试算值</div>
            <div class="detail-hero-val">
              {{ detailLoading ? '计算中...' : detailTotalDisplay }}
              <span class="detail-hero-unit">{{ detailMetric.unit || '' }}</span>
            </div>
          </div>
          <a-space>
            <a-button size="small" @click="openEditModal(detailMetric)">编辑口径</a-button>
            <a-button type="primary" size="small" @click="emit('navigate', 'adhoc')">去即席查询下钻</a-button>
          </a-space>
        </div>

        <!-- 按日趋势微图 -->
        <div class="detail-section">
          <div class="detail-section-title">近期按日趋势预览</div>
          <a-spin :loading="detailLoading" style="width: 100%">
            <div v-if="detailTrendPoints.length" class="trend-box">
              <svg viewBox="0 0 560 155" class="trend-svg" preserveAspectRatio="none">
                <path :d="detailTrendAreaPath" fill="rgba(22, 93, 255, 0.10)" />
                <path :d="detailTrendPath" fill="none" stroke="#165dff" stroke-width="2.2" />
                <g v-for="(pt, idx) in detailTrendPoints" :key="idx">
                  <circle :cx="pt.x" :cy="pt.y" r="3.5" fill="#fff" stroke="#165dff" stroke-width="2">
                    <title>{{ pt.label }}: {{ formatNum(pt.raw) }}</title>
                  </circle>
                  <text
                    v-if="detailTrendPoints.length <= 10 || idx % Math.ceil(detailTrendPoints.length / 6) === 0"
                    :x="pt.x"
                    y="146"
                    text-anchor="middle"
                    font-size="10"
                    fill="var(--dmp-text-secondary)"
                  >
                    {{ pt.shortLabel }}
                  </text>
                </g>
              </svg>
            </div>
            <a-empty v-else description="暂无趋势数据" />
          </a-spin>
        </div>

        <!-- 业务口径与技术元数据 -->
        <div class="detail-section">
          <div class="detail-section-title">口径与元数据</div>
          <a-descriptions :column="2" size="small" bordered>
            <a-descriptions-item label="指标类型">{{ typeLabel(detailMetric.metric_type) }}</a-descriptions-item>
            <a-descriptions-item label="状态 / 版本">
              <a-tag :color="statusColor(detailMetric.status)" size="small" bordered>{{ statusLabel(detailMetric.status) }}</a-tag>
              v{{ detailMetric.current_version || 1 }}
            </a-descriptions-item>
            <a-descriptions-item label="所属模型">{{ detailMetric.model_code }}</a-descriptions-item>
            <a-descriptions-item label="业务域">{{ detailMetric.domain_code || '-' }}</a-descriptions-item>
            <a-descriptions-item label="业务负责人">{{ detailMetric.biz_owner || '-' }}</a-descriptions-item>
            <a-descriptions-item label="技术负责人">{{ detailMetric.tech_owner || '-' }}</a-descriptions-item>
            <a-descriptions-item label="业务口径" :span="2">{{ detailMetric.biz_caliber || '暂无说明' }}</a-descriptions-item>
          </a-descriptions>
        </div>

        <div class="detail-section">
          <div class="detail-section-title">技术计算公式 (SQL)</div>
          <div class="dmp-code-block" style="font-size: 12px">{{ detailMetric.formula_expr || '-' }}</div>
        </div>

        <div class="detail-section">
          <div class="detail-section-title">DWS 预聚合加速覆盖</div>
          <a-space v-if="coveringPreAggs.length" wrap>
            <a-tag v-for="pa in coveringPreAggs" :key="pa" color="purple" bordered>{{ pa }}</a-tag>
          </a-space>
          <span v-else style="font-size: 12px; color: var(--dmp-text-secondary)">
            暂未被 DWS 预聚合宽表覆盖（查询时将自动回退明细表动态计算）
          </span>
        </div>
      </template>
    </a-drawer>

    <!-- 版本历史与快照 Diff 对比抽屉 -->
    <a-drawer
      v-model:visible="verDrawerVisible"
      :title="`版本历史与快照对比 · ${activeVersionMetric?.metric_code || ''}`"
      :width="680"
      :footer="false"
    >
      <a-empty v-if="!versions.length" description="暂无历史版本快照" />
      <div v-else class="version-list">
        <div v-for="ver in versions" :key="ver.version_no" class="version-card">
          <div class="version-head">
            <a-space size="small">
              <a-tag color="arcoblue" bordered>v{{ ver.version_no }}</a-tag>
              <span style="font-weight: 600; font-size: 13px">{{ ver.change_log || '更新指标' }}</span>
              <a-tag v-if="ver.version_no === activeVersionMetric?.current_version" color="green" size="small">当前生效</a-tag>
            </a-space>
            <a-space size="small">
              <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                {{ ver.published_by }} · {{ ver.published_at || '' }}
              </span>
              <a-button
                v-if="ver.version_no !== activeVersionMetric?.current_version"
                size="mini"
                type="outline"
                @click="rollback(ver.version_no)"
              >
                回滚至此版本
              </a-button>
            </a-space>
          </div>

          <div v-if="ver.parsed" class="version-body">
            <div v-if="ver.diffs.length" style="margin-bottom: 8px">
              <a-space wrap size="mini">
                <a-tag v-for="d in ver.diffs" :key="d" size="small" color="orange" bordered>{{ d }}</a-tag>
              </a-space>
            </div>
            <div class="ver-row">
              <span class="ver-lbl">公式：</span>
              <code class="ver-code">{{ ver.parsed.formulaExpr || '-' }}</code>
            </div>
            <div class="ver-row">
              <span class="ver-lbl">口径：</span>
              <span>{{ ver.parsed.bizCaliber || '-' }}</span>
            </div>
            <div class="ver-row">
              <span class="ver-lbl">单位 / 状态：</span>
              <span>{{ ver.parsed.unit || '-' }} · {{ ver.parsed.status || 'published' }}</span>
            </div>
          </div>
        </div>
      </div>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

const metrics = ref<any[]>([]);
const models = ref<any[]>([]);
const keyword = ref('');
const modelFilter = ref<string | undefined>(undefined);
const typeFilter = ref<string | undefined>(undefined);
const statusFilter = ref<string | undefined>(undefined);
const loading = ref(false);
const reloading = ref(false);

// Modal state
const modalVisible = ref(false);
const isEdit = ref(false);
const saving = ref(false);
const formFactColumns = ref<Array<{ name: string; type: string }>>([]);
const trialLoading = ref(false);
const trialResult = ref<{ ok: boolean; value?: string; durationMs?: number; error?: string } | null>(null);

const derivedHelper = reactive({ baseMetric: '', condition: "t.channel_code = 'IOS'" });
const compositeHelper = reactive({ numerator: '', denominator: '' });

const metricForm = reactive({
  metricCode: '',
  metricName: '',
  metricType: 'ATOMIC',
  domainCode: 'trade',
  modelCode: 'sm_trade_order',
  aggType: 'SUM',
  formulaExpr: 'SUM(t.pay_amt)',
  unit: '元',
  formatPattern: '#,##0.00',
  bizCaliber: '',
  techOwner: 'data_team',
  bizOwner: 'biz_ops',
  status: 'published',
  changeLog: '控制台发布',
});

// Detail Drawer
const detailVisible = ref(false);
const detailMetric = ref<any>(null);
const detailLoading = ref(false);
const detailTotal = ref<number | null>(null);
const detailTrendRaw = ref<Array<{ label: string; raw: number }>>([]);

// Version Drawer
const verDrawerVisible = ref(false);
const activeVersionMetric = ref<any>(null);
const versions = ref<any[]>([]);

// KPIs & Filters
const atomicCount = computed(() => metrics.value.filter((m) => m.metric_type === 'ATOMIC').length);
const derivedCompositeCount = computed(() => metrics.value.filter((m) => m.metric_type !== 'ATOMIC').length);
const publishedCount = computed(() => metrics.value.filter((m) => (m.status || 'published') === 'published').length);

const filteredMetrics = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return metrics.value.filter((m) => {
    if (modelFilter.value && m.model_code !== modelFilter.value) return false;
    if (typeFilter.value && m.metric_type !== typeFilter.value) return false;
    if (statusFilter.value && (m.status || 'published') !== statusFilter.value) return false;
    if (kw) {
      const hay = `${m.metric_code} ${m.metric_name} ${m.formula_expr || ''} ${m.biz_caliber || ''}`.toLowerCase();
      if (!hay.includes(kw)) return false;
    }
    return true;
  });
});

const atomicMetricsInModel = computed(() =>
  metrics.value.filter((m) => m.model_code === metricForm.modelCode && m.metric_type === 'ATOMIC')
);

const detailTotalDisplay = computed(() => (detailTotal.value === null ? '-' : formatNum(detailTotal.value)));

const coveringPreAggs = computed(() => {
  if (!detailMetric.value) return [];
  const model = models.value.find((m) => m.model_code === detailMetric.value.model_code);
  if (!model || !Array.isArray(model.preAggs)) return [];
  return model.preAggs
    .filter((p: any) => Array.isArray(p.metrics) && p.metrics.includes(detailMetric.value.metric_code))
    .map((p: any) => p.targetTable || p.name);
});

const detailTrendPoints = computed(() => {
  const list = detailTrendRaw.value;
  if (!list.length) return [];
  const maxV = Math.max(...list.map((i) => i.raw), 1);
  const minV = Math.min(...list.map((i) => i.raw), 0);
  const span = Math.max(maxV - minV, 1);
  const left = 24;
  const right = 536;
  const top = 16;
  const bottom = 124;
  const step = list.length > 1 ? (right - left) / (list.length - 1) : 0;
  return list.map((item, idx) => ({
    ...item,
    shortLabel: item.label.length > 10 ? item.label.slice(-5) : item.label,
    x: list.length > 1 ? left + idx * step : (left + right) / 2,
    y: bottom - ((item.raw - minV) / span) * (bottom - top),
  }));
});

const detailTrendPath = computed(() =>
  detailTrendPoints.value.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ')
);

const detailTrendAreaPath = computed(() => {
  const pts = detailTrendPoints.value;
  if (pts.length < 2) return '';
  return `${detailTrendPath.value} L ${pts[pts.length - 1].x.toFixed(1)} 124 L ${pts[0].x.toFixed(1)} 124 Z`;
});

function formatNum(v: any): string {
  if (v === undefined || v === null || Number.isNaN(Number(v))) return '-';
  const num = Number(v);
  return Number.isInteger(num) ? num.toLocaleString() : num.toLocaleString(undefined, { maximumFractionDigits: 2 });
}

function typeColor(t: string) {
  return ({ ATOMIC: 'arcoblue', DERIVED: 'cyan', COMPOSITE: 'purple' } as Record<string, string>)[t] || 'gray';
}

function typeLabel(t: string) {
  return ({ ATOMIC: '原子指标', DERIVED: '派生指标', COMPOSITE: '复合指标' } as Record<string, string>)[t] || t;
}

function statusColor(s?: string) {
  const v = (s || 'published').toLowerCase();
  if (v === 'published') return 'green';
  if (v === 'draft') return 'orange';
  return 'gray';
}

function statusLabel(s?: string) {
  const v = (s || 'published').toLowerCase();
  if (v === 'published') return '已发布';
  if (v === 'draft') return '草稿';
  return '已下线';
}

async function loadAll() {
  loading.value = true;
  try {
    const [mdRes, mtRes] = await Promise.all([
      dmpApi.listDataModels(),
      dmpApi.listAdminMetrics().catch(() => dmpApi.listMetrics()),
    ]);
    models.value = mdRes.items || [];
    metrics.value = mtRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载指标列表失败');
  } finally {
    loading.value = false;
  }
}

async function reloadYaml() {
  reloading.value = true;
  try {
    const res = await dmpApi.reloadSemanticYaml();
    Message.success(`热加载完成：${res.modelsLoaded} 个模型，${res.metricsLoaded} 个指标`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    reloading.value = false;
  }
}

async function onFormModelChange() {
  const model = models.value.find((m) => m.model_code === metricForm.modelCode);
  if (!model) {
    formFactColumns.value = [];
    return;
  }
  metricForm.domainCode = model.domain_code || metricForm.domainCode;
  const fullTable = `${model.fact_schema}.${model.fact_table}`;
  try {
    const res = await dmpApi.introspectColumns('ds_local_duckdb', fullTable);
    formFactColumns.value = (res.items || []).map((c: any) => ({
      name: String(c.column_name || c.COLUMN_NAME || c.columnName || ''),
      type: String(c.data_type || c.DATA_TYPE || c.dataType || ''),
    })).filter((c) => c.name);
  } catch {
    formFactColumns.value = [];
  }
}

function applyAtomicField(col: string) {
  const agg = metricForm.aggType;
  if (agg === 'COUNT_DISTINCT') metricForm.formulaExpr = `COUNT(DISTINCT t.${col})`;
  else if (agg === 'EXPR') metricForm.formulaExpr = `SUM(t.${col})`;
  else metricForm.formulaExpr = `${agg}(t.${col})`;
}

function generateDerivedFormula() {
  const base = atomicMetricsInModel.value.find((m) => m.metric_code === derivedHelper.baseMetric);
  if (!base || !derivedHelper.condition.trim()) {
    Message.warning('请选择基准原子指标并填写业务限定条件');
    return;
  }
  const f = String(base.formula_expr || '').trim();
  const cond = derivedHelper.condition.trim();
  const sumMatch = f.match(/^(SUM|AVG|MAX|MIN)\((.+)\)$/i);
  const cntDistMatch = f.match(/^COUNT\(\s*DISTINCT\s+(.+)\)$/i);
  if (sumMatch) {
    metricForm.formulaExpr = `${sumMatch[1].toUpperCase()}(CASE WHEN ${cond} THEN ${sumMatch[2]} ELSE 0 END)`;
  } else if (cntDistMatch) {
    metricForm.formulaExpr = `COUNT(DISTINCT CASE WHEN ${cond} THEN ${cntDistMatch[1]} ELSE NULL END)`;
  } else {
    metricForm.formulaExpr = `SUM(CASE WHEN ${cond} THEN 1 ELSE 0 END)`;
  }
  metricForm.aggType = 'EXPR';
  Message.success('已生成派生指标条件聚合公式');
}

function generateCompositeFormula() {
  const num = atomicMetricsInModel.value.find((m) => m.metric_code === compositeHelper.numerator);
  const den = atomicMetricsInModel.value.find((m) => m.metric_code === compositeHelper.denominator);
  if (!num || !den) {
    Message.warning('请选择分子指标与分母指标');
    return;
  }
  metricForm.formulaExpr = `CASE WHEN (${den.formula_expr}) = 0 THEN 0 ELSE (${num.formula_expr}) * 1.0 / (${den.formula_expr}) END`;
  metricForm.aggType = 'EXPR';
  Message.success('已生成防除零复合比率公式');
}

function buildModelFromClause(modelCode: string): { fromClause: string; timeCol: string } {
  const model = models.value.find((m) => m.model_code === modelCode);
  if (!model) throw new Error(`未找到数据模型: ${modelCode}`);
  const joins = (model.joins || [])
    .map((j: any) => `${j.type || 'LEFT'} JOIN ${j.table} ${j.name} ON ${j.on}`)
    .join(' ');
  return {
    fromClause: `FROM ${model.fact_schema}.${model.fact_table} t ${joins}`,
    timeCol: model.time_column || 'pay_date',
  };
}

async function runFormulaTrial() {
  if (!metricForm.formulaExpr.trim()) {
    Message.warning('请先填写 SQL 计算公式');
    return;
  }
  trialLoading.value = true;
  trialResult.value = null;
  const t0 = performance.now();
  try {
    const { fromClause } = buildModelFromClause(metricForm.modelCode);
    const sql = `SELECT ${metricForm.formulaExpr.trim()} AS metric_val ${fromClause}`;
    const res = await dmpApi.queryDatasource('ds_local_duckdb', sql);
    const val = res.rows?.[0]?.metric_val;
    trialResult.value = {
      ok: true,
      value: formatNum(val),
      durationMs: Math.round(performance.now() - t0),
    };
  } catch (e: any) {
    trialResult.value = { ok: false, error: e.message || '公式试算失败' };
  } finally {
    trialLoading.value = false;
  }
}

async function openEditModal(record: any | null, asClone = false) {
  trialResult.value = null;
  if (record) {
    isEdit.value = !asClone;
    metricForm.metricCode = asClone ? `${record.metric_code}_copy` : record.metric_code;
    metricForm.metricName = asClone ? `${record.metric_name} (副本)` : record.metric_name;
    metricForm.metricType = record.metric_type || 'ATOMIC';
    metricForm.domainCode = record.domain_code || 'trade';
    metricForm.modelCode = record.model_code || models.value[0]?.model_code || 'sm_trade_order';
    metricForm.aggType = record.agg_type || 'SUM';
    metricForm.formulaExpr = record.formula_expr || '';
    metricForm.unit = record.unit || '';
    metricForm.formatPattern = record.format_pattern || '#,##0.00';
    metricForm.bizCaliber = record.biz_caliber || '';
    metricForm.techOwner = record.tech_owner || 'data_team';
    metricForm.bizOwner = record.biz_owner || 'biz_ops';
    metricForm.status = record.status || 'published';
    metricForm.changeLog = asClone ? `克隆自 ${record.metric_code}` : '控制台更新口径';
  } else {
    isEdit.value = false;
    Object.assign(metricForm, {
      metricCode: '',
      metricName: '',
      metricType: 'ATOMIC',
      domainCode: models.value[0]?.domain_code || 'trade',
      modelCode: models.value[0]?.model_code || 'sm_trade_order',
      aggType: 'SUM',
      formulaExpr: 'SUM(t.pay_amt)',
      unit: '元',
      formatPattern: '#,##0.00',
      bizCaliber: '',
      techOwner: 'data_team',
      bizOwner: 'biz_ops',
      status: 'published',
      changeLog: '新建指标发布',
    });
  }
  modalVisible.value = true;
  await onFormModelChange();
}

function cloneMetric(record: any) {
  openEditModal(record, true);
}

async function submitMetric() {
  if (!metricForm.metricCode.trim() || !metricForm.metricName.trim() || !metricForm.formulaExpr.trim()) {
    Message.warning('请填写指标编码、名称与 SQL 公式');
    return;
  }
  saving.value = true;
  try {
    await dmpApi.saveMetric(metricForm);
    Message.success('指标已保存并生成新版本快照');
    modalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    saving.value = false;
  }
}

async function changeStatus(code: string, targetStatus: string) {
  try {
    await dmpApi.changeMetricStatus(code, targetStatus);
    Message.success(`指标 ${code} 已切换为「${statusLabel(targetStatus)}」`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function openDetailDrawer(record: any) {
  detailMetric.value = record;
  detailTotal.value = null;
  detailTrendRaw.value = [];
  detailVisible.value = true;
  detailLoading.value = true;
  try {
    const { fromClause, timeCol } = buildModelFromClause(record.model_code);
    const formula = record.formula_expr;
    if (formula) {
      const [totRes, trendRes] = await Promise.all([
        dmpApi.queryDatasource('ds_local_duckdb', `SELECT ${formula} AS v ${fromClause}`),
        dmpApi.queryDatasource(
          'ds_local_duckdb',
          `SELECT CAST(t.${timeCol} AS VARCHAR) AS dt, ${formula} AS v ${fromClause} GROUP BY 1 ORDER BY 1 ASC LIMIT 30`
        ),
      ]);
      const v = totRes.rows?.[0]?.v;
      detailTotal.value = v !== undefined && v !== null ? Number(v) : null;
      detailTrendRaw.value = (trendRes.rows || []).map((r: any) => ({
        label: String(r.dt ?? ''),
        raw: Number(r.v ?? 0),
      }));
    }
  } catch {
    // non-fatal preview error
  } finally {
    detailLoading.value = false;
  }
}

async function openVersions(record: any) {
  activeVersionMetric.value = record;
  versions.value = [];
  verDrawerVisible.value = true;
  try {
    const res = await dmpApi.listMetricVersions(record.metric_code);
    versions.value = (res.items || []).map((v: any) => {
      let parsed: any = null;
      try {
        parsed = v.yaml_snapshot ? JSON.parse(v.yaml_snapshot) : null;
      } catch {
        parsed = null;
      }
      const diffs: string[] = [];
      if (parsed && record) {
        if ((parsed.formulaExpr || '') !== (record.formula_expr || '')) diffs.push('公式与当前不同');
        if ((parsed.bizCaliber || '') !== (record.biz_caliber || '')) diffs.push('口径与当前不同');
        if ((parsed.unit || '') !== (record.unit || '')) diffs.push('单位与当前不同');
      }
      return { ...v, parsed, diffs };
    });
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function rollback(versionNo: number) {
  if (!activeVersionMetric.value) return;
  try {
    await dmpApi.rollbackMetric(activeVersionMetric.value.metric_code, versionNo);
    Message.success(`已回滚至 v${versionNo}`);
    await loadAll();
    const updated = metrics.value.find((m) => m.metric_code === activeVersionMetric.value.metric_code);
    if (updated) await openVersions(updated);
  } catch (e: any) {
    Message.error(e.message);
  }
}

onMounted(loadAll);
</script>

<style scoped>
.metric-name-link {
  font-weight: 600;
  color: #165dff;
  cursor: pointer;
}
.metric-name-link:hover {
  text-decoration: underline;
}
.formula-helper {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px dashed var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 12px;
}
.helper-title {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 7px;
}
.modal-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 10px;
  border-top: 1px solid var(--dmp-border);
}
.detail-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-radius: 10px;
  background: linear-gradient(135deg, rgba(22, 93, 255, 0.08), rgba(15, 198, 194, 0.06));
  border: 1px solid rgba(22, 93, 255, 0.2);
  margin-bottom: 16px;
}
.detail-hero-val {
  font-size: 26px;
  font-weight: 700;
  color: var(--dmp-text);
  font-variant-numeric: tabular-nums;
  margin-top: 2px;
}
.detail-hero-unit {
  font-size: 13px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
  margin-left: 4px;
}
.detail-section {
  margin-bottom: 16px;
}
.detail-section-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 8px;
  color: var(--dmp-text);
}
.trend-box {
  padding: 8px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.trend-svg {
  width: 100%;
  height: 150px;
  display: block;
}
.version-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.version-card {
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  padding: 12px 14px;
  background: var(--dmp-surface-subtle);
}
.version-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.version-body {
  font-size: 12px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.ver-row {
  display: flex;
  gap: 6px;
}
.ver-lbl {
  color: var(--dmp-text-secondary);
  flex-shrink: 0;
}
.ver-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  word-break: break-all;
}
</style>
