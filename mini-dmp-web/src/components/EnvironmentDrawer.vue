<template>
  <a-drawer
    :visible="visible"
    title="多环境隔离与发布中心（DEV / TEST / PROD）"
    :width="820"
    :footer="false"
    @cancel="$emit('update:visible', false)"
  >
    <a-tabs v-model:active-key="activeTab" size="small">
      <!-- Tab 1: 环境配置 -->
      <a-tab-pane key="envs" title="环境隔离配置">
        <a-alert type="info" style="margin-bottom: 12px">
          切换顶部环境后，所有请求自动携带 <code>X-DMP-Env</code>；在 <strong>DEV / TEST</strong> 下运行 ETL 时，输出表会自动加上对应 Schema 前缀（如 <code>dev_dwd.*</code>），彻底避免调试污染生产表。
        </a-alert>

        <div v-for="env in environments" :key="env.env_code" class="env-card">
          <div class="env-card-hdr">
            <a-space>
              <a-tag :color="envColor(env.env_code)" size="medium">{{ env.env_code }}</a-tag>
              <strong>{{ env.env_name }}</strong>
              <span class="env-desc">{{ env.description }}</span>
            </a-space>
            <a-space>
              <a-button size="mini" type="outline" @click="openEditEnv(env)">编辑隔离规则</a-button>
              <a-button
                size="mini"
                :type="currentEnv === env.env_code ? 'primary' : 'secondary'"
                @click="$emit('switch-env', env.env_code)"
              >
                {{ currentEnv === env.env_code ? '当前激活' : '切换至此环境' }}
              </a-button>
            </a-space>
          </div>
          <div class="env-meta-row">
            <span>Schema 隔离前缀：<code>{{ env.schema_prefix || '(无 · 写标准数仓)' }}</code></span>
            <span>变量数：<strong>{{ Object.keys(env.variables || {}).length }}</strong> 个</span>
            <span>数据源映射：<strong>{{ Object.keys(env.dsMapping || {}).length }}</strong> 项</span>
          </div>
        </div>
      </a-tab-pane>

      <!-- Tab 2: 跨环境发布推广 -->
      <a-tab-pane key="promote" title="跨环境发布推广">
        <a-form :model="promoteForm" layout="vertical" size="small">
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="资产类型" required>
                <a-select v-model="promoteForm.assetType" @change="onAssetTypeChange">
                  <a-option value="ETL_TRANSFORM">可视化 ETL 转换</a-option>
                  <a-option value="WORKFLOW">工作流 DAG</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="16">
              <a-form-item label="选择待发布资产" required>
                <a-select v-model="promoteForm.assetCode" @change="loadRoutingPreview">
                  <a-option v-for="a in assetOptions" :key="a.code" :value="a.code">
                    {{ a.name }} ({{ a.code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>

          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="源环境" required>
                <a-select v-model="promoteForm.fromEnv">
                  <a-option value="DEV">DEV（开发）</a-option>
                  <a-option value="TEST">TEST（测试）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="目标发布环境" required>
                <a-select v-model="promoteForm.toEnv" @change="loadRoutingPreview">
                  <a-option value="TEST">TEST（测试）</a-option>
                  <a-option value="PROD">PROD（生产）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="发布说明">
                <a-input v-model="promoteForm.changeNote" placeholder="如 逻辑回归通过，发布上线" />
              </a-form-item>
            </a-col>
          </a-row>

          <div v-if="promoteForm.assetType === 'ETL_TRANSFORM' && routingRoutes.length" style="margin-bottom: 12px">
            <div style="font-size: 12px; font-weight: 600; margin-bottom: 6px">
              目标环境（{{ promoteForm.toEnv }}）表与数据源自动路由预览：
            </div>
            <a-table :data="routingRoutes" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
              <template #columns>
                <a-table-column title="步骤" data-index="stepTitle" :width="150" />
                <a-table-column title="类型" data-index="stepType" :width="120" />
                <a-table-column title="画布原目标" data-index="originalTarget" />
                <a-table-column title="实际路由目标">
                  <template #cell="{ record }">
                    <code style="color: #165dff">{{ record.routedTarget }}</code>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </div>

          <a-button type="primary" :loading="promoting" @click="doPromote">
            一键发布推广（{{ promoteForm.fromEnv }} → {{ promoteForm.toEnv }}）
          </a-button>
        </a-form>
      </a-tab-pane>

      <!-- Tab 3: 发布审计与一键回滚 -->
      <a-tab-pane key="releases" :title="`发布审计与回滚（${releases.length}）`">
        <a-table :data="releases" :pagination="{ pageSize: 8 }" size="mini" :bordered="{ wrapper: true, cell: false }">
          <template #columns>
            <a-table-column title="ID" data-index="id" :width="55" />
            <a-table-column title="资产" :width="180">
              <template #cell="{ record }">
                <strong>{{ record.asset_name }}</strong>
                <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.asset_code }}</div>
              </template>
            </a-table-column>
            <a-table-column title="推广路径" :width="120">
              <template #cell="{ record }">
                <a-tag size="small" :color="envColor(record.from_env)">{{ record.from_env }}</a-tag>
                →
                <a-tag size="small" :color="envColor(record.to_env)">{{ record.to_env }}</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="版本" :width="65">
              <template #cell="{ record }">v{{ record.version_no }}</template>
            </a-table-column>
            <a-table-column title="状态" :width="95">
              <template #cell="{ record }">
                <a-tag :color="record.status === 'PUBLISHED' ? 'green' : 'orange'" size="small">{{ record.status }}</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="发布说明" data-index="change_note" :ellipsis="true" :tooltip="true" />
            <a-table-column title="操作" :width="90">
              <template #cell="{ record }">
                <a-popconfirm content="确认将该资产回滚到此版本快照？" @ok="doRollback(record.id)">
                  <a-button size="mini" status="warning">回滚</a-button>
                </a-popconfirm>
              </template>
            </a-table-column>
          </template>
        </a-table>
      </a-tab-pane>
    </a-tabs>

    <!-- 编辑单个环境配置弹窗 -->
    <a-modal v-model:visible="editModal" :title="`编辑环境配置 · ${editForm.envCode}`" @ok="saveEnvEdit">
      <a-form :model="editForm" layout="vertical" size="small">
        <a-form-item label="环境名称"><a-input v-model="editForm.envName" /></a-form-item>
        <a-form-item label="Schema 自动隔离前缀（PROD 建议留空，DEV/TEST 如 dev_ / test_）">
          <a-input v-model="editForm.schemaPrefix" placeholder="如 dev_ 或留空" />
        </a-form-item>
        <a-form-item label="环境变量字典 JSON（可在算子中用 ${var} 引用）">
          <a-textarea v-model="editForm.variablesText" :auto-size="{ minRows: 3, maxRows: 6 }" style="font-family: ui-monospace, monospace" />
        </a-form-item>
        <a-form-item label="数据源跨环境映射 JSON（原数据源编码 -> 目标环境数据源编码）">
          <a-textarea v-model="editForm.dsMappingText" :auto-size="{ minRows: 2, maxRows: 5 }" style="font-family: ui-monospace, monospace" />
        </a-form-item>
        <a-form-item label="环境说明"><a-input v-model="editForm.description" /></a-form-item>
      </a-form>
    </a-modal>
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const props = defineProps<{ visible: boolean; currentEnv: string }>();
defineEmits<{ (e: 'update:visible', v: boolean): void; (e: 'switch-env', env: string): void }>();

const activeTab = ref('envs');
const environments = ref<any[]>([]);
const releases = ref<any[]>([]);
const transforms = ref<any[]>([]);
const workflows = ref<any[]>([]);
const routingRoutes = ref<any[]>([]);
const promoting = ref(false);

const promoteForm = reactive({
  assetType: 'ETL_TRANSFORM',
  assetCode: '',
  fromEnv: 'DEV',
  toEnv: 'TEST',
  changeNote: '',
});

const editModal = ref(false);
const editForm = reactive({
  envCode: '',
  envName: '',
  schemaPrefix: '',
  description: '',
  readOnlyGuard: false,
  variablesText: '{}',
  dsMappingText: '{}',
});

const assetOptions = computed(() => {
  if (promoteForm.assetType === 'WORKFLOW') {
    return workflows.value.map((w) => ({ code: w.workflow_code, name: w.workflow_name }));
  }
  return transforms.value.map((t) => ({ code: t.transform_code, name: t.transform_name }));
});

function envColor(code: string) {
  if (code === 'DEV') return 'green';
  if (code === 'TEST') return 'orange';
  return 'red';
}

async function loadAll() {
  try {
    const [envRes, relRes, trRes, wfRes] = await Promise.all([
      dmpApi.listEnvironments(),
      dmpApi.listEnvReleases(),
      dmpApi.listEtlTransforms(),
      dmpApi.listWorkflows(),
    ]);
    environments.value = envRes.items || [];
    releases.value = relRes.items || [];
    transforms.value = trRes.items || [];
    workflows.value = wfRes.items || [];
    if (!promoteForm.assetCode && transforms.value.length) {
      promoteForm.assetCode = transforms.value[0].transform_code;
      await loadRoutingPreview();
    }
  } catch (e: any) {
    Message.error(e.message);
  }
}

function onAssetTypeChange() {
  promoteForm.assetCode = assetOptions.value[0]?.code || '';
  routingRoutes.value = [];
  if (promoteForm.assetType === 'ETL_TRANSFORM' && promoteForm.assetCode) {
    loadRoutingPreview();
  }
}

async function loadRoutingPreview() {
  if (promoteForm.assetType !== 'ETL_TRANSFORM' || !promoteForm.assetCode) {
    routingRoutes.value = [];
    return;
  }
  try {
    const res = await dmpApi.previewEnvRouting(promoteForm.assetCode, promoteForm.toEnv);
    routingRoutes.value = res.routes || [];
  } catch {
    routingRoutes.value = [];
  }
}

function openEditEnv(env: any) {
  editForm.envCode = env.env_code;
  editForm.envName = env.env_name;
  editForm.schemaPrefix = env.schema_prefix || '';
  editForm.description = env.description || '';
  editForm.readOnlyGuard = !!env.read_only_guard;
  editForm.variablesText = JSON.stringify(env.variables || {}, null, 2);
  editForm.dsMappingText = JSON.stringify(env.dsMapping || {}, null, 2);
  editModal.value = true;
}

async function saveEnvEdit() {
  try {
    const variables = JSON.parse(editForm.variablesText || '{}');
    const dsMapping = JSON.parse(editForm.dsMappingText || '{}');
    await dmpApi.updateEnvironment(editForm.envCode, {
      envName: editForm.envName,
      schemaPrefix: editForm.schemaPrefix,
      description: editForm.description,
      readOnlyGuard: editForm.readOnlyGuard,
      variables,
      dsMapping,
    });
    editModal.value = false;
    Message.success(`环境 ${editForm.envCode} 隔离配置已保存`);
    await loadAll();
  } catch (e: any) {
    Message.error(`保存失败：${e.message}`);
  }
}

async function doPromote() {
  if (!promoteForm.assetCode) {
    Message.warning('请选择待发布资产');
    return;
  }
  promoting.value = true;
  try {
    const res = await dmpApi.promoteEnvAsset({ ...promoteForm });
    Message.success(`发布成功：${res.asset_code} 已推广至 ${res.to_env} (v${res.version_no})`);
    promoteForm.changeNote = '';
    await loadAll();
    activeTab.value = 'releases';
  } catch (e: any) {
    Message.error(`发布失败：${e.message}`);
  } finally {
    promoting.value = false;
  }
}

async function doRollback(id: number) {
  try {
    const res = await dmpApi.rollbackEnvRelease(id);
    Message.success(`已回滚 ${res.assetCode} 至 v${res.versionNo}`);
    await loadAll();
  } catch (e: any) {
    Message.error(`回滚失败：${e.message}`);
  }
}

watch(
  () => props.visible,
  (v) => {
    if (v) loadAll();
  }
);
</script>

<style scoped>
.env-card {
  padding: 12px 14px;
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  margin-bottom: 10px;
  background: var(--dmp-surface-subtle);
}
.env-card-hdr {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.env-desc {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.env-meta-row {
  margin-top: 8px;
  display: flex;
  gap: 20px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
</style>
