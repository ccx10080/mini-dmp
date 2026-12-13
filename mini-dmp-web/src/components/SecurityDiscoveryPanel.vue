<template>
  <div class="disc-panel">
    <!-- 顶部 L1-L4 分级分布与待审态势条 -->
    <div class="disc-summary-strip">
      <div class="disc-level-pills">
        <span class="disc-strip-title">L1–L4 资产列分级分布</span>
        <a-tag color="green" bordered size="small">L1 公开: {{ summary.levelDistribution.L1 || 0 }}</a-tag>
        <a-tag color="gold" bordered size="small">L2 内部: {{ summary.levelDistribution.L2 || 0 }}</a-tag>
        <a-tag color="orangered" bordered size="small">L3 敏感: {{ summary.levelDistribution.L3 || 0 }}</a-tag>
        <a-tag color="red" bordered size="small">L4 机密: {{ summary.levelDistribution.L4 || 0 }}</a-tag>
        <span class="disc-divider">|</span>
        <span class="disc-stat-item">
          待确认发现：<strong class="is-orange">{{ summary.resultStatusCounts.PENDING || 0 }}</strong>
        </span>
        <span class="disc-stat-item">
          已打标：<strong class="is-green">{{ summary.resultStatusCounts.CONFIRMED || 0 }}</strong>
        </span>
        <span class="disc-stat-item">
          已忽略：<strong>{{ summary.resultStatusCounts.IGNORED || 0 }}</strong>
        </span>
      </div>
      <a-space size="mini">
        <a-button size="mini" @click="detectorModal = true">
          识别规则库 ({{ detectors.length }})
        </a-button>
        <a-button size="mini" @click="historyModal = true">
          扫描记录 ({{ tasks.length }})
        </a-button>
      </a-space>
    </div>

    <!-- 扫描与筛选工具栏 -->
    <div class="disc-toolbar">
      <a-space wrap size="small">
        <a-select
          v-model="scanForm.tableId"
          size="small"
          allow-clear
          allow-search
          style="width: 220px"
          placeholder="扫描范围：全库资产表"
        >
          <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
            [{{ t.layer }}] {{ t.fullName }}
          </a-option>
        </a-select>
        <a-select v-model="scanForm.sampleSize" size="small" style="width: 115px">
          <a-option :value="20">采样 20 行</a-option>
          <a-option :value="50">采样 50 行</a-option>
          <a-option :value="100">采样 100 行</a-option>
        </a-select>
        <a-button type="primary" size="small" :loading="scanning" @click="triggerScan">
          立即执行敏感扫描
        </a-button>
      </a-space>

      <a-space wrap size="small">
        <a-select v-model="filters.status" size="small" style="width: 110px" @change="loadResults">
          <a-option value="ALL">全部状态</a-option>
          <a-option value="PENDING">待确认</a-option>
          <a-option value="CONFIRMED">已打标</a-option>
          <a-option value="IGNORED">已忽略</a-option>
        </a-select>
        <a-select v-model="filters.suggestedLevel" size="small" style="width: 110px" @change="loadResults">
          <a-option value="ALL">全部分级</a-option>
          <a-option value="L4">L4 机密</a-option>
          <a-option value="L3">L3 敏感</a-option>
          <a-option value="L2">L2 内部</a-option>
        </a-select>
        <a-select v-model="filters.category" size="small" style="width: 120px" @change="loadResults">
          <a-option value="ALL">全部分类</a-option>
          <a-option value="PII">PII 个人隐私</a-option>
          <a-option value="FINANCIAL">FINANCIAL 财务</a-option>
          <a-option value="SECRET">SECRET 凭证</a-option>
          <a-option value="NETWORK">NETWORK 网络</a-option>
          <a-option value="CORPORATE">CORPORATE 企业</a-option>
        </a-select>
        <a-button size="small" :loading="loading" @click="loadAll">刷新</a-button>
      </a-space>
    </div>

    <!-- 批量操作提示条 -->
    <div v-if="selectedIds.length" class="disc-batch-bar">
      <span>已选中 <strong>{{ selectedIds.length }}</strong> 条敏感发现结果</span>
      <a-space size="small">
        <a-button type="primary" size="mini" @click="openConfirmModal(selectedIds)">
          批量确认打标（可选自动生成 CLS 策略）
        </a-button>
        <a-button size="mini" status="warning" @click="batchIgnore(selectedIds)">
          批量忽略误报
        </a-button>
        <a-button size="mini" @click="selectedIds = []">取消选择</a-button>
      </a-space>
    </div>

    <!-- 敏感发现结果表格 -->
    <a-table
      v-model:selected-keys="selectedIds"
      row-key="id"
      :row-selection="{ type: 'checkbox', showCheckedAll: true }"
      :data="results"
      :loading="loading"
      :pagination="{ pageSize: 10 }"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="资产表 / 列" :width="210">
          <template #cell="{ record }">
            <div class="disc-mono" style="font-weight: 600">{{ record.column_name }}</div>
            <div class="disc-sub">{{ record.full_table }} ({{ record.data_type || '-' }})</div>
          </template>
        </a-table-column>
        <a-table-column title="分级建议" :width="145">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-tag :color="levelColor(record.current_level)" size="small">{{ record.current_level || 'L1' }}</a-tag>
              <span>→</span>
              <a-tag :color="levelColor(record.confirmed_level || record.suggested_level)" bordered size="small">
                {{ record.confirmed_level || record.suggested_level }}
              </a-tag>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="识别类型 / 分类" :width="165">
          <template #cell="{ record }">
            <div>{{ record.detector_name }}</div>
            <a-tag size="small" color="arcoblue" style="margin-top: 2px">{{ record.category }}</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="置信度" :width="120">
          <template #cell="{ record }">
            <a-progress
              :percent="Number(record.confidence || 0)"
              size="small"
              :color="(record.confidence || 0) >= 0.85 ? '#f53f3f' : '#ff7d00'"
            />
          </template>
        </a-table-column>
        <a-table-column title="命中依据与脱敏样例预览">
          <template #cell="{ record }">
            <div style="font-size: 12px">{{ record.reason }}</div>
            <div class="disc-sub disc-mono">{{ record.sample_preview }}</div>
          </template>
        </a-table-column>
        <a-table-column title="推荐脱敏" :width="125">
          <template #cell="{ record }">
            <a-tag color="orange" size="small">{{ record.recommended_mask }}</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="状态" :width="90" align="center">
          <template #cell="{ record }">
            <a-tag v-if="record.status === 'CONFIRMED'" color="green" size="small">已打标</a-tag>
            <a-tag v-else-if="record.status === 'IGNORED'" color="gray" size="small">已忽略</a-tag>
            <a-tag v-else color="orangered" size="small">待确认</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="操作" :width="140" fixed="right">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-button
                v-if="record.status !== 'CONFIRMED'"
                size="mini"
                type="primary"
                @click="openConfirmModal([record.id], record.suggested_level)"
              >
                确认
              </a-button>
              <a-button
                v-if="record.status === 'PENDING'"
                size="mini"
                @click="batchIgnore([record.id])"
              >
                忽略
              </a-button>
              <span v-if="record.status === 'CONFIRMED'" class="disc-sub">{{ record.confirmed_by || 'admin' }}</span>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>

    <!-- 确认打标弹窗 -->
    <a-modal
      v-model:visible="confirmModal"
      title="确认敏感分级打标"
      :width="480"
      :ok-loading="submitting"
      @ok="submitConfirm"
    >
      <a-form :model="confirmForm" layout="vertical" size="small">
        <a-form-item label="确认范围">
          <span class="disc-sub">共 {{ confirmForm.resultIds.length }} 个敏感字段，将自动回写资产目录的 security_level</span>
        </a-form-item>
        <a-form-item label="覆盖敏感级别（留空则采用各列推荐分级）">
          <a-select v-model="confirmForm.overrideLevel" allow-clear placeholder="保持各自推荐分级">
            <a-option value="L2">统一打标为 L2（内部）</a-option>
            <a-option value="L3">统一打标为 L3（敏感）</a-option>
            <a-option value="L4">统一打标为 L4（机密）</a-option>
          </a-select>
        </a-form-item>
        <a-form-item label="同步生成列级脱敏策略（CLS）">
          <a-switch v-model="confirmForm.autoCreateClsPolicy" size="small" />
          <span class="disc-sub" style="margin-left: 8px">开启后按推荐脱敏算法为受控角色自动生成物理列脱敏规则</span>
        </a-form-item>
        <a-form-item v-if="confirmForm.autoCreateClsPolicy" label="自动生成策略适用角色">
          <a-select v-model="confirmForm.clsRoleCode" allow-create allow-search>
            <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
          </a-select>
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 识别规则库弹窗 -->
    <a-modal v-model:visible="detectorModal" title="内置敏感数据识别器 (SensitiveDataDetector SPI)" :width="680" :footer="false">
      <a-table :data="detectors" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="编码" data-index="code" :width="160">
            <template #cell="{ record }"><span class="disc-mono">{{ record.code }}</span></template>
          </a-table-column>
          <a-table-column title="识别类型" data-index="displayName" />
          <a-table-column title="分类" data-index="category" :width="110">
            <template #cell="{ record }"><a-tag color="arcoblue" size="small">{{ record.category }}</a-tag></template>
          </a-table-column>
          <a-table-column title="默认分级" data-index="defaultLevel" :width="90">
            <template #cell="{ record }">
              <a-tag :color="levelColor(record.defaultLevel)" bordered size="small">{{ record.defaultLevel }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="推荐脱敏" data-index="recommendedMask" :width="135">
            <template #cell="{ record }"><a-tag color="orange" size="small">{{ record.recommendedMask }}</a-tag></template>
          </a-table-column>
        </template>
      </a-table>
    </a-modal>

    <!-- 扫描历史弹窗 -->
    <a-modal v-model:visible="historyModal" title="敏感数据扫描任务历史" :width="720" :footer="false">
      <a-table :data="tasks" :pagination="{ pageSize: 8 }" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="任务名称" data-index="task_name" />
          <a-table-column title="扫描表/列" :width="120">
            <template #cell="{ record }">{{ record.scanned_tables }} 表 / {{ record.scanned_columns }} 列</template>
          </a-table-column>
          <a-table-column title="命中敏感列" :width="100" align="center">
            <template #cell="{ record }">
              <a-tag :color="(record.matched_columns || 0) > 0 ? 'orangered' : 'green'" size="small">
                {{ record.matched_columns || 0 }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="触发人" data-index="created_by" :width="90" />
          <a-table-column title="完成时间" data-index="finished_at" :width="165" />
        </template>
      </a-table>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

defineProps<{
  tableOptions: Array<{ id: number; layer: string; fullName: string }>;
  rolePresetOptions: string[];
}>();

const emit = defineEmits<{
  (e: 'cls-changed'): void;
}>();

const loading = ref(false);
const scanning = ref(false);
const submitting = ref(false);

const detectors = ref<any[]>([]);
const tasks = ref<any[]>([]);
const results = ref<any[]>([]);
const selectedIds = ref<number[]>([]);

const summary = reactive({
  totalColumns: 0,
  sensitiveColumns: 0,
  highRiskColumns: 0,
  levelDistribution: { L1: 0, L2: 0, L3: 0, L4: 0 } as Record<string, number>,
  resultStatusCounts: { PENDING: 0, CONFIRMED: 0, IGNORED: 0 } as Record<string, number>,
});

const scanForm = reactive({
  tableId: undefined as number | undefined,
  sampleSize: 50,
});

const filters = reactive({
  status: 'ALL',
  suggestedLevel: 'ALL',
  category: 'ALL',
});

const detectorModal = ref(false);
const historyModal = ref(false);
const confirmModal = ref(false);
const confirmForm = reactive({
  resultIds: [] as number[],
  overrideLevel: undefined as string | undefined,
  autoCreateClsPolicy: true,
  clsRoleCode: 'guest',
});

function levelColor(lv: string) {
  if (lv === 'L4') return 'red';
  if (lv === 'L3') return 'orangered';
  if (lv === 'L2') return 'gold';
  return 'green';
}

async function loadResults() {
  loading.value = true;
  try {
    const res = await dmpApi.listSensitiveDiscoveryResults({
      status: filters.status,
      suggestedLevel: filters.suggestedLevel,
      category: filters.category,
    });
    results.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载敏感发现结果失败');
  } finally {
    loading.value = false;
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [detRes, sumRes, taskRes, resList] = await Promise.all([
      dmpApi.listSensitiveDetectors(),
      dmpApi.getSensitiveDiscoverySummary(),
      dmpApi.listSensitiveDiscoveryTasks(20),
      dmpApi.listSensitiveDiscoveryResults({
        status: filters.status,
        suggestedLevel: filters.suggestedLevel,
        category: filters.category,
      }),
    ]);
    detectors.value = detRes.items || [];
    tasks.value = taskRes.items || [];
    results.value = resList.items || [];
    summary.totalColumns = sumRes.totalColumns || 0;
    summary.sensitiveColumns = sumRes.sensitiveColumns || 0;
    summary.highRiskColumns = sumRes.highRiskColumns || 0;
    summary.levelDistribution = sumRes.levelDistribution || { L1: 0, L2: 0, L3: 0, L4: 0 };
    summary.resultStatusCounts = sumRes.resultStatusCounts || { PENDING: 0, CONFIRMED: 0, IGNORED: 0 };
  } catch (e: any) {
    Message.error(e.message || '加载敏感发现工作台失败');
  } finally {
    loading.value = false;
  }
}

async function triggerScan() {
  scanning.value = true;
  try {
    const res = await dmpApi.runSensitiveDiscoveryScan({
      tableId: scanForm.tableId,
      sampleSize: scanForm.sampleSize,
    });
    Message.success(`扫描完成：共扫描 ${res.scannedTables} 表 ${res.scannedColumns} 列，识别敏感列 ${res.matchedColumns} 个`);
    selectedIds.value = [];
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '敏感扫描执行失败');
  } finally {
    scanning.value = false;
  }
}

function openConfirmModal(ids: number[], defaultLevel?: string) {
  confirmForm.resultIds = [...ids];
  confirmForm.overrideLevel = ids.length === 1 ? defaultLevel : undefined;
  confirmForm.autoCreateClsPolicy = true;
  confirmForm.clsRoleCode = 'guest';
  confirmModal.value = true;
}

async function submitConfirm() {
  if (!confirmForm.resultIds.length) return;
  submitting.value = true;
  try {
    const res = await dmpApi.confirmSensitiveDiscoveryResults({
      resultIds: confirmForm.resultIds,
      overrideLevel: confirmForm.overrideLevel,
      autoCreateClsPolicy: confirmForm.autoCreateClsPolicy,
      clsRoleCode: confirmForm.clsRoleCode,
    });
    Message.success(
      `已确认打标 ${res.confirmedCount} 列` +
        (res.createdClsPolicies > 0 ? `，并同步生成 ${res.createdClsPolicies} 条 CLS 脱敏策略` : '')
    );
    confirmModal.value = false;
    selectedIds.value = [];
    await loadAll();
    if (res.createdClsPolicies > 0) {
      emit('cls-changed');
    }
  } catch (e: any) {
    Message.error(e.message || '确认打标失败');
  } finally {
    submitting.value = false;
  }
}

async function batchIgnore(ids: number[]) {
  if (!ids.length) return;
  try {
    const res = await dmpApi.ignoreSensitiveDiscoveryResults({ resultIds: ids });
    Message.success(`已忽略 ${res.ignoredCount} 条敏感发现结果`);
    selectedIds.value = [];
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '操作失败');
  }
}

onMounted(loadAll);
</script>

<style scoped>
.disc-summary-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  margin: 8px 0 12px;
  border-radius: 10px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.disc-level-pills {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.disc-strip-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text);
}
.disc-divider {
  color: var(--dmp-border);
}
.disc-stat-item {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.is-orange { color: #ff7d00; }
.is-green { color: #00b42a; }

.disc-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.disc-batch-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 14px;
  margin-bottom: 10px;
  border-radius: 8px;
  background: rgba(22, 93, 255, 0.06);
  border: 1px solid rgba(22, 93, 255, 0.25);
  font-size: 12px;
}
.disc-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.disc-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
</style>
