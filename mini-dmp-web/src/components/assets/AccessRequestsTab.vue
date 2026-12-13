<template>
  <div>
    <div class="dmp-card">
      <div class="unified-facet-bar">
        <a-space wrap size="small">
          <a-radio-group
            v-model="requestStatusFilter"
            type="button"
            size="small"
            @change="loadAccessRequests"
          >
            <a-radio value="ALL">全部</a-radio>
            <a-radio value="PENDING">待审批</a-radio>
            <a-radio value="APPROVED">已通过</a-radio>
            <a-radio value="REJECTED">已驳回</a-radio>
          </a-radio-group>
          <a-button size="small" :loading="requestsLoading" @click="loadAccessRequests">刷新申请单</a-button>
        </a-space>
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          共 {{ accessRequests.length }} 条权限申请记录 · 数据集市自助消费审批闭环
        </span>
      </div>

      <a-table
        :data="accessRequests"
        :loading="requestsLoading"
        :pagination="{ pageSize: 10 }"
        size="small"
        row-key="requestId"
        :scroll="{ x: 1080 }"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="申请资产" :width="240">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-tag :color="assetTypeColor(record.assetType)" size="small" bordered>
                  {{ record.assetType }}
                </a-tag>
                <span style="font-weight: 600">{{ record.assetName }}</span>
              </a-space>
              <div class="unified-urn">{{ record.assetUrn }}</div>
            </template>
          </a-table-column>
          <a-table-column title="申请人" data-index="applicant" :width="100" />
          <a-table-column title="申请权限" :width="110">
            <template #cell="{ record }">
              <a-tag size="small" color="arcoblue" bordered>{{ accessLevelLabel(record.accessLevel) }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="有效期" :width="82">
            <template #cell="{ record }">{{ record.expireDays }} 天</template>
          </a-table-column>
          <a-table-column title="申请理由" data-index="reason" :width="240" ellipsis tooltip />
          <a-table-column title="状态" :width="92">
            <template #cell="{ record }">
              <a-tag :color="requestStatusColor(record.status)" size="small">
                {{ requestStatusLabel(record.status) }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="审批信息" :width="180">
            <template #cell="{ record }">
              <template v-if="record.reviewer">
                <div style="font-size: 12px">{{ record.reviewer }}</div>
                <div class="unified-asset-sub">{{ record.reviewComment || '无备注' }}</div>
              </template>
              <span v-else class="unified-asset-sub">待审批</span>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="145" fixed="right">
            <template #cell="{ record }">
              <a-space v-if="record.status === 'PENDING'" size="mini">
                <a-button size="mini" type="primary" status="success" @click="openReviewModal(record, 'APPROVE')">
                  通过
                </a-button>
                <a-button size="mini" status="danger" @click="openReviewModal(record, 'REJECT')">
                  驳回
                </a-button>
              </a-space>
              <span v-else class="unified-asset-sub">{{ formatTime(record.reviewedAt || record.createdAt) }}</span>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 权限申请审批弹窗 -->
    <a-modal
      v-model:visible="reviewModalVisible"
      :title="reviewDraft.action === 'APPROVE' ? '审批通过权限申请' : '驳回权限申请'"
      :ok-loading="reviewSaving"
      @ok="submitReviewDecision"
    >
      <a-form :model="reviewDraft" layout="vertical" size="small">
        <a-form-item label="申请单与资产">
          <div>{{ reviewDraft.assetName }}（申请人：{{ reviewDraft.applicant }}）</div>
        </a-form-item>
        <a-form-item label="审批人">
          <a-input v-model="reviewDraft.reviewer" placeholder="admin" />
        </a-form-item>
        <a-form-item label="审批意见">
          <a-textarea
            v-model="reviewDraft.reviewComment"
            :auto-size="{ minRows: 2, maxRows: 4 }"
            :placeholder="reviewDraft.action === 'APPROVE' ? '如：同意授权，请遵循脱敏与数据安全规范' : '请填写驳回原因...'"
          />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';
import {
  accessLevelLabel,
  assetTypeColor,
  formatTime,
  requestStatusColor,
  requestStatusLabel,
} from '../../composables/useAssetCatalogMeta';

const emit = defineEmits<{
  (e: 'refresh-all'): void;
}>();

const accessRequests = ref<any[]>([]);
const requestsLoading = ref(false);
const requestStatusFilter = ref<'ALL' | 'PENDING' | 'APPROVED' | 'REJECTED'>('ALL');

const reviewModalVisible = ref(false);
const reviewSaving = ref(false);
const reviewDraft = reactive({
  requestId: '',
  assetName: '',
  applicant: '',
  action: 'APPROVE' as 'APPROVE' | 'REJECT',
  reviewer: 'admin',
  reviewComment: '',
});

async function loadAccessRequests() {
  requestsLoading.value = true;
  try {
    const res = await dmpApi.listAssetAccessRequests({
      status: requestStatusFilter.value === 'ALL' ? undefined : requestStatusFilter.value,
    });
    accessRequests.value = res?.items || [];
  } catch (e: any) {
    Message.error(e?.message || '加载权限申请单失败');
  } finally {
    requestsLoading.value = false;
  }
}

function openReviewModal(req: any, action: 'APPROVE' | 'REJECT') {
  reviewDraft.requestId = req.requestId;
  reviewDraft.assetName = req.assetName;
  reviewDraft.applicant = req.applicant;
  reviewDraft.action = action;
  reviewDraft.reviewer = 'admin';
  reviewDraft.reviewComment = action === 'APPROVE' ? '同意授权，请遵循数据安全规范' : '';
  reviewModalVisible.value = true;
}

async function submitReviewDecision() {
  reviewSaving.value = true;
  try {
    await dmpApi.reviewAssetAccessRequest(reviewDraft.requestId, {
      action: reviewDraft.action,
      reviewer: reviewDraft.reviewer,
      reviewComment: reviewDraft.reviewComment,
    });
    Message.success(reviewDraft.action === 'APPROVE' ? '已审批通过' : '已驳回该申请单');
    reviewModalVisible.value = false;
    await loadAccessRequests();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '审批操作失败');
  } finally {
    reviewSaving.value = false;
  }
}

onMounted(() => {
  loadAccessRequests();
});

defineExpose({ loadAccessRequests });
</script>
