<template>
  <div class="grant-panel">
    <!-- 顶部临时授权态势条 -->
    <div class="grant-summary-strip">
      <div class="grant-stats">
        <span class="grant-title">TTL 临时授权与自动回收态势</span>
        <a-tag color="green" bordered size="small">生效中: {{ summary.activeCount }}</a-tag>
        <a-tag :color="summary.expiringSoonCount > 0 ? 'orangered' : 'gray'" bordered size="small">
          24h 内即将到期: {{ summary.expiringSoonCount }}
        </a-tag>
        <a-tag color="gray" bordered size="small">已到期回收: {{ summary.expiredCount }}</a-tag>
        <a-tag color="red" bordered size="small">已手动吊销: {{ summary.revokedCount }}</a-tag>
        <span class="grant-divider">|</span>
        <span class="grant-sub">资产目录审批自动下发：<strong>{{ summary.fromCatalogCount }}</strong> 条</span>
      </div>
      <a-space size="mini">
        <a-button size="mini" :loading="sweeping" @click="runSweep">
          执行到期回收巡检
        </a-button>
        <a-button type="primary" size="mini" @click="openCreateModal">
          签发临时授权 (TTL)
        </a-button>
      </a-space>
    </div>

    <!-- 筛选工具栏 -->
    <div class="grant-toolbar">
      <a-space wrap size="small">
        <a-select v-model="filters.status" size="small" style="width: 120px" @change="loadAll">
          <a-option value="ALL">全部状态</a-option>
          <a-option value="ACTIVE">生效中</a-option>
          <a-option value="EXPIRED">已到期</a-option>
          <a-option value="REVOKED">已吊销</a-option>
        </a-select>
        <a-input
          v-model="filters.granteeId"
          size="small"
          allow-clear
          style="width: 170px"
          placeholder="搜索被授权人/角色"
          @press-enter="loadAll"
        />
        <a-input
          v-model="filters.assetUrn"
          size="small"
          allow-clear
          style="width: 210px"
          placeholder="搜索资产表名 / URN"
          @press-enter="loadAll"
        />
        <a-button size="small" :loading="loading" @click="loadAll">查询</a-button>
      </a-space>
      <span class="grant-sub">
        提示：在「资产目录」中审批通过权限申请单时，系统将按申请期限自动签发对应 TTL 临时授权，到期后自动恢复脱敏。
      </span>
    </div>

    <!-- 临时授权列表 -->
    <a-table
      :data="grants"
      :loading="loading"
      :pagination="{ pageSize: 8 }"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="授权主体" :width="155">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-tag :color="record.grantee_type === 'ROLE' ? 'purple' : 'arcoblue'" size="small">
                {{ record.grantee_type }}
              </a-tag>
              <span class="grant-mono" style="font-weight: 600">{{ record.grantee_id }}</span>
            </a-space>
          </template>
        </a-table-column>
        <a-table-column title="目标资产 / 豁免列" :width="230">
          <template #cell="{ record }">
            <div class="grant-mono">{{ record.target_resource }}</div>
            <div class="grant-sub">
              列：{{ record.target_column || '整表 (*)' }}
              <a-tag v-if="record.source_request_id" color="cyan" size="small" style="margin-left: 4px">
                申请单 {{ record.source_request_id }}
              </a-tag>
            </div>
          </template>
        </a-table-column>
        <a-table-column title="权限类型" :width="115">
          <template #cell="{ record }">
            <a-tag :color="record.grant_type === 'UNMASK' ? 'orangered' : 'blue'" bordered size="small">
              {{ record.grant_type === 'UNMASK' ? '明文豁免' : record.grant_type }}
            </a-tag>
          </template>
        </a-table-column>
        <a-table-column title="到期时间 / 剩余 TTL" :width="195">
          <template #cell="{ record }">
            <div class="grant-mono">{{ record.expires_at_str || record.expires_at }}</div>
            <div v-if="record.status === 'ACTIVE'" class="grant-sub">
              <a-tag v-if="record.expiring_soon" color="orangered" size="small">
                剩余 {{ record.remaining_hours }}h（即将到期）
              </a-tag>
              <span v-else>剩余约 {{ Math.floor((record.remaining_hours || 0) / 24) }} 天 {{ (record.remaining_hours || 0) % 24 }}h</span>
            </div>
          </template>
        </a-table-column>
        <a-table-column title="授权说明">
          <template #cell="{ record }">
            <div style="font-size: 12px">{{ record.reason || '-' }}</div>
            <div class="grant-sub">签发人：{{ record.granted_by || 'admin' }}</div>
          </template>
        </a-table-column>
        <a-table-column title="状态" :width="88" align="center">
          <template #cell="{ record }">
            <a-tag v-if="record.status === 'ACTIVE'" color="green" size="small">生效中</a-tag>
            <a-tag v-else-if="record.status === 'EXPIRED'" color="gray" size="small">已到期</a-tag>
            <a-tag v-else color="red" size="small">已吊销</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="操作" :width="150" fixed="right">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-button size="mini" type="outline" @click="handleExtend(record.id)">
                续期 +7天
              </a-button>
              <a-popconfirm
                v-if="record.status === 'ACTIVE'"
                content="确认立即吊销该临时授权？吊销后默认脱敏策略立即重新生效。"
                @ok="handleRevoke(record.id)"
              >
                <a-button size="mini" status="danger">吊销</a-button>
              </a-popconfirm>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>

    <!-- 签发临时授权弹窗 -->
    <a-modal
      v-model:visible="createModal"
      title="签发 TTL 临时授权（支持明文豁免）"
      :width="560"
      :ok-loading="saving"
      @ok="submitCreate"
    >
      <a-form :model="grantForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="主体类型" required>
              <a-select v-model="grantForm.granteeType">
                <a-option value="USER">用户 (USER)</a-option>
                <a-option value="ROLE">角色 (ROLE)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="16">
            <a-form-item :label="grantForm.granteeType === 'ROLE' ? '目标角色 (roleCode)' : '目标用户 ID (X-User-Id)'" required>
              <a-select
                v-if="grantForm.granteeType === 'ROLE'"
                v-model="grantForm.granteeId"
                allow-create
                allow-search
                placeholder="选择或输入角色"
              >
                <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
              </a-select>
              <a-input v-else v-model="grantForm.granteeId" placeholder="例如 alice / biz_analyst" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="目标资产表 / 语义模型" required>
              <a-select v-model="grantForm.targetResource" allow-create allow-search placeholder="选择资产表或输入模型编码">
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.fullName">
                  [表] {{ t.fullName }}
                </a-option>
                <a-option v-for="m in modelOptions" :key="m.model_code" :value="m.model_code">
                  [模型] {{ m.model_name || m.model_code }} ({{ m.model_code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="限定列名（留空表示整表豁免）">
              <a-input v-model="grantForm.targetColumn" placeholder="如 mobile（可选）" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="授权类型" required>
              <a-select v-model="grantForm.grantType">
                <a-option value="UNMASK">UNMASK（明文查看豁免脱敏）</a-option>
                <a-option value="EXPORT">EXPORT（导出明文授权）</a-option>
                <a-option value="READ">READ（普通只读访问）</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="有效期限 (TTL 天数)" required>
              <a-input-number v-model="grantForm.expireDays" :min="1" :max="365" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="授权事由">
          <a-input v-model="grantForm.reason" placeholder="例如：月度财务对账临时开通明文查看" />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

defineProps<{
  tableOptions: Array<{ id: number; layer: string; fullName: string }>;
  modelOptions: any[];
  rolePresetOptions: string[];
}>();

const loading = ref(false);
const saving = ref(false);
const sweeping = ref(false);
const grants = ref<any[]>([]);

const summary = reactive({
  activeCount: 0,
  expiringSoonCount: 0,
  expiredCount: 0,
  revokedCount: 0,
  fromCatalogCount: 0,
});

const filters = reactive({
  status: 'ALL',
  granteeId: '',
  assetUrn: '',
});

const createModal = ref(false);
const grantForm = reactive({
  granteeType: 'USER' as 'USER' | 'ROLE',
  granteeId: '',
  targetResource: '',
  targetColumn: '',
  grantType: 'UNMASK',
  expireDays: 7,
  reason: '',
});

async function loadAll() {
  loading.value = true;
  try {
    const [listRes, sumRes] = await Promise.all([
      dmpApi.listSecurityTempGrants({
        status: filters.status,
        granteeId: filters.granteeId || undefined,
        assetUrn: filters.assetUrn || undefined,
      }),
      dmpApi.getSecurityTempGrantSummary(),
    ]);
    grants.value = listRes.items || [];
    Object.assign(summary, sumRes);
  } catch (e: any) {
    Message.error(e.message || '加载临时授权列表失败');
  } finally {
    loading.value = false;
  }
}

function openCreateModal() {
  Object.assign(grantForm, {
    granteeType: 'USER',
    granteeId: '',
    targetResource: '',
    targetColumn: '',
    grantType: 'UNMASK',
    expireDays: 7,
    reason: '',
  });
  createModal.value = true;
}

async function submitCreate() {
  if (!grantForm.granteeId.trim() || !grantForm.targetResource.trim()) {
    Message.warning('请填写授权主体与目标资产');
    return;
  }
  saving.value = true;
  try {
    await dmpApi.createSecurityTempGrant({
      granteeType: grantForm.granteeType,
      granteeId: grantForm.granteeId.trim(),
      targetResource: grantForm.targetResource.trim(),
      targetColumn: grantForm.targetColumn.trim() || undefined,
      grantType: grantForm.grantType,
      expireDays: grantForm.expireDays,
      reason: grantForm.reason.trim() || undefined,
    });
    Message.success('TTL 临时授权已签发并立即生效');
    createModal.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '签发失败');
  } finally {
    saving.value = false;
  }
}

async function handleExtend(id: number) {
  try {
    await dmpApi.extendSecurityTempGrant(id, 7);
    Message.success('已续期 7 天');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '续期失败');
  }
}

async function handleRevoke(id: number) {
  try {
    await dmpApi.revokeSecurityTempGrant(id, '管理员手动吊销');
    Message.success('已立即吊销，默认脱敏策略已重新生效');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '吊销失败');
  }
}

async function runSweep() {
  sweeping.value = true;
  try {
    const res = await dmpApi.sweepExpiredSecurityGrants();
    Message.success(`到期回收巡检完成，共回收 ${res.expiredCount} 条过期授权`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '巡检失败');
  } finally {
    sweeping.value = false;
  }
}

onMounted(loadAll);
</script>

<style scoped>
.grant-summary-strip {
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
.grant-stats {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.grant-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text);
}
.grant-divider {
  color: var(--dmp-border);
}
.grant-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.grant-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.grant-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
</style>
