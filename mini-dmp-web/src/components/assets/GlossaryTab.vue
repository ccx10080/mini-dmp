<template>
  <div>
    <div class="dmp-card">
      <div class="unified-facet-bar">
        <a-space wrap size="small">
          <a-input-search
            v-model="glossaryFilters.keyword"
            size="small"
            placeholder="搜索术语名称 / 英文名 / 同义词 / 标准口径..."
            style="width: 300px"
            allow-clear
            @search="loadGlossary"
            @press-enter="loadGlossary"
            @clear="loadGlossary"
          />
          <a-select
            v-model="glossaryFilters.category"
            size="small"
            allow-clear
            placeholder="全部分类"
            style="width: 145px"
            @change="loadGlossary"
          >
            <a-option v-for="cat in glossaryCategories" :key="cat" :value="cat">{{ cat }}</a-option>
          </a-select>
          <a-button size="small" :loading="glossaryLoading" @click="loadGlossary">刷新</a-button>
        </a-space>
        <a-button type="primary" size="small" @click="openGlossaryModal()">
          <template #icon><icon-plus /></template>
          新增业务术语
        </a-button>
      </div>

      <a-table
        :data="glossaryTerms"
        :loading="glossaryLoading"
        :pagination="{ pageSize: 10 }"
        size="small"
        row-key="termId"
        :scroll="{ x: 980 }"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="术语名称" :width="210">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.termName }}</div>
              <div v-if="record.enName" class="unified-asset-sub">{{ record.enName }}</div>
            </template>
          </a-table-column>
          <a-table-column title="分类" :width="105">
            <template #cell="{ record }">
              <a-tag size="small" color="purple" bordered>{{ record.category }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="标准业务定义" :width="320">
            <template #cell="{ record }">
              <div style="font-size: 12.5px; line-height: 1.5">{{ record.definition }}</div>
              <div v-if="record.synonyms" class="unified-asset-sub">同义词：{{ record.synonyms }}</div>
            </template>
          </a-table-column>
          <a-table-column title="绑定资产" :width="105">
            <template #cell="{ record }">
              <a-tag
                :color="record.bindingCount > 0 ? 'arcoblue' : 'gray'"
                size="small"
                bordered
                style="cursor: pointer"
                @click="openBindingDrawer(record)"
              >
                {{ record.bindingCount || 0 }} 个资产
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="责任人 / 状态" :width="125">
            <template #cell="{ record }">
              <div>{{ record.owner }}</div>
              <a-tag
                :color="record.status === 'ACTIVE' ? 'green' : 'orange'"
                size="small"
                style="margin-top: 2px"
              >
                {{ record.status === 'ACTIVE' ? '生效中' : '已废弃' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="200">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="mini" type="outline" @click="openBindingDrawer(record)">绑定资产</a-button>
                <a-button size="mini" @click="openGlossaryModal(record)">编辑</a-button>
                <a-popconfirm content="确认删除该业务术语及其所有资产绑定？" @ok="removeGlossaryTerm(record.termId)">
                  <a-button size="mini" status="danger">删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 新增 / 编辑业务术语弹窗 -->
    <a-modal
      v-model:visible="glossaryModalVisible"
      :title="glossaryDraft.termId ? '编辑业务术语' : '新增业务术语'"
      :ok-loading="glossarySaving"
      @ok="saveGlossaryTerm"
    >
      <a-form :model="glossaryDraft" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="术语名称" required>
              <a-input v-model="glossaryDraft.termName" placeholder="如：成交额 (GMV)" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="英文全称 / 缩写">
              <a-input v-model="glossaryDraft.enName" placeholder="如：Gross Merchandise Value" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="业务分类">
              <a-input v-model="glossaryDraft.category" placeholder="交易指标 / 门店零售 / 数据合规" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="责任人">
              <a-input v-model="glossaryDraft.owner" placeholder="trade_ops" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="状态">
              <a-select v-model="glossaryDraft.status">
                <a-option value="ACTIVE">生效中</a-option>
                <a-option value="DEPRECATED">已废弃</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="同义词（逗号分隔）">
          <a-input v-model="glossaryDraft.synonyms" placeholder="如：交易额,支付金额,流水" />
        </a-form-item>
        <a-form-item label="标准业务定义与口径" required>
          <a-textarea
            v-model="glossaryDraft.definition"
            :auto-size="{ minRows: 3, maxRows: 6 }"
            placeholder="清晰描述业务含义、统计范围与剔除规则..."
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 术语-资产绑定管理抽屉 -->
    <a-drawer
      v-model:visible="bindingDrawerVisible"
      :title="activeGlossaryTerm ? `术语资产绑定 · ${activeGlossaryTerm.termName}` : '术语资产绑定'"
      :width="'min(620px, 95vw)'"
      :footer="false"
    >
      <template v-if="activeGlossaryTerm">
        <div class="detail-header-strip" style="margin-bottom: 14px">
          <div>
            <div style="font-weight: 600">{{ activeGlossaryTerm.termName }}</div>
            <div class="unified-asset-sub">{{ activeGlossaryTerm.definition }}</div>
          </div>
        </div>

        <div style="display: flex; gap: 8px; margin-bottom: 14px; flex-wrap: wrap">
          <a-select
            v-model="bindingAssetUrn"
            size="small"
            allow-search
            placeholder="选择要绑定的全域资产（表 / 指标 / 模型 / API / 看板 / 报表）"
            style="flex: 1; min-width: 240px"
          >
            <a-option v-for="a in unifiedItems" :key="a.urn" :value="a.urn">
              [{{ a.assetTypeLabel }}] {{ a.name }} ({{ a.code }})
            </a-option>
          </a-select>
          <a-input
            v-model="bindingColumnName"
            size="small"
            placeholder="可选：字段名（表资产）"
            style="width: 155px"
          />
          <a-button size="small" type="primary" :loading="bindingSaving" @click="addGlossaryBinding">
            绑定
          </a-button>
        </div>

        <div style="font-size: 13px; font-weight: 600; margin-bottom: 8px">
          已绑定资产 ({{ activeGlossaryTerm.bindings?.length || 0 }})
        </div>
        <a-empty v-if="!(activeGlossaryTerm.bindings?.length)" description="暂未绑定任何资产" />
        <div v-for="b in activeGlossaryTerm.bindings || []" :key="`${b.assetUrn}-${b.columnName}`" class="relation-card">
          <div>
            <div class="unified-urn" style="font-weight: 600; color: var(--dmp-text)">{{ b.assetUrn }}</div>
            <div class="unified-asset-sub">
              {{ b.columnName ? `绑定字段：${b.columnName} · ` : '' }}绑定时间：{{ b.boundAt }}
            </div>
          </div>
          <a-button size="mini" status="danger" @click="removeGlossaryBinding(b)">解绑</a-button>
        </div>
      </template>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

defineProps<{
  unifiedItems: any[];
}>();

const emit = defineEmits<{
  (e: 'refresh-all'): void;
}>();

const glossaryTerms = ref<any[]>([]);
const glossaryLoading = ref(false);
const glossaryFilters = reactive({
  keyword: '',
  category: undefined as string | undefined,
});

const glossaryCategories = computed(() =>
  Array.from(
    new Set([
      '交易指标',
      '门店零售',
      '数据合规',
      '通用业务',
      ...glossaryTerms.value.map((t) => t.category).filter(Boolean),
    ])
  )
);

const glossaryModalVisible = ref(false);
const glossarySaving = ref(false);
const glossaryDraft = reactive({
  termId: '',
  termName: '',
  enName: '',
  category: '交易指标',
  definition: '',
  synonyms: '',
  owner: 'data_team',
  status: 'ACTIVE',
});

const bindingDrawerVisible = ref(false);
const activeGlossaryTerm = ref<any | null>(null);
const bindingAssetUrn = ref<string | undefined>(undefined);
const bindingColumnName = ref('');
const bindingSaving = ref(false);

async function loadGlossary() {
  glossaryLoading.value = true;
  try {
    const res = await dmpApi.listGlossaryTerms({
      keyword: glossaryFilters.keyword.trim() || undefined,
      category: glossaryFilters.category || undefined,
    });
    glossaryTerms.value = res?.items || [];
    if (activeGlossaryTerm.value) {
      const fresh = glossaryTerms.value.find((t) => t.termId === activeGlossaryTerm.value.termId);
      if (fresh) activeGlossaryTerm.value = fresh;
    }
  } catch (e: any) {
    Message.error(e?.message || '加载业务术语表失败');
  } finally {
    glossaryLoading.value = false;
  }
}

function openGlossaryModal(term?: any) {
  glossaryDraft.termId = term?.termId || '';
  glossaryDraft.termName = term?.termName || '';
  glossaryDraft.enName = term?.enName || '';
  glossaryDraft.category = term?.category || '交易指标';
  glossaryDraft.definition = term?.definition || '';
  glossaryDraft.synonyms = term?.synonyms || '';
  glossaryDraft.owner = term?.owner || 'data_team';
  glossaryDraft.status = term?.status || 'ACTIVE';
  glossaryModalVisible.value = true;
}

async function saveGlossaryTerm() {
  if (!glossaryDraft.termName.trim() || !glossaryDraft.definition.trim()) {
    Message.warning('请填写术语名称和标准业务定义');
    return;
  }
  glossarySaving.value = true;
  try {
    await dmpApi.saveGlossaryTerm({ ...glossaryDraft });
    Message.success(glossaryDraft.termId ? '术语已更新' : '术语已创建');
    glossaryModalVisible.value = false;
    await loadGlossary();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '保存业务术语失败');
  } finally {
    glossarySaving.value = false;
  }
}

async function removeGlossaryTerm(termId: string) {
  try {
    await dmpApi.deleteGlossaryTerm(termId);
    Message.success('术语已删除');
    await loadGlossary();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '删除术语失败');
  }
}

function openBindingDrawer(term: any) {
  activeGlossaryTerm.value = term;
  bindingAssetUrn.value = undefined;
  bindingColumnName.value = '';
  bindingDrawerVisible.value = true;
}

async function addGlossaryBinding() {
  if (!activeGlossaryTerm.value || !bindingAssetUrn.value) {
    Message.warning('请选择要绑定的全域资产');
    return;
  }
  bindingSaving.value = true;
  try {
    await dmpApi.saveGlossaryBinding(activeGlossaryTerm.value.termId, {
      assetUrn: bindingAssetUrn.value,
      columnName: bindingColumnName.value.trim(),
      bound: true,
    });
    Message.success('已绑定资产');
    bindingAssetUrn.value = undefined;
    bindingColumnName.value = '';
    await loadGlossary();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '绑定失败');
  } finally {
    bindingSaving.value = false;
  }
}

async function removeGlossaryBinding(b: any) {
  if (!activeGlossaryTerm.value) return;
  try {
    await dmpApi.saveGlossaryBinding(activeGlossaryTerm.value.termId, {
      assetUrn: b.assetUrn,
      columnName: b.columnName || '',
      bound: false,
    });
    Message.success('已解除绑定');
    await loadGlossary();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '解绑失败');
  }
}

onMounted(() => {
  loadGlossary();
});

defineExpose({ loadGlossary });
</script>
