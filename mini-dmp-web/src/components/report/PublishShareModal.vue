<template>
  <a-modal
    :visible="visible"
    title="发布报表与版本管理"
    :width="560"
    :footer="false"
    @cancel="$emit('update:visible', false)"
  >
    <div class="pub-section">
      <div class="pub-section-title">发布新不可变版本</div>
      <div class="pub-desc">
        发布后将生成只读访问链接，所有查看人按自身角色实时执行 RLS/CLS 权限隔离，不会修改草稿。
      </div>
      <a-space style="width: 100%; margin-top: 8px">
        <a-input
          v-model="changeLog"
          placeholder="填写本次发布变更说明（可选）"
          style="width: 390px"
          allow-clear
        />
        <a-button type="primary" :loading="publishing" @click="doPublish">立即发布</a-button>
      </a-space>
    </div>

    <div v-if="shortCode" class="pub-link-box">
      <div class="pub-link-label">
        <a-tag color="green" size="small">已发布 v{{ publishedVersion }}</a-tag>
        <span>发布态只读分享链接：</span>
      </div>
      <div class="pub-link-row">
        <a-input :model-value="publishedUrl" readonly size="small" />
        <a-button size="small" type="outline" @click="copyUrl">复制链接</a-button>
        <a-button size="small" @click="openPublished">预览发布态</a-button>
      </div>
    </div>

    <div class="pub-section" style="margin-top: 16px">
      <div class="pub-section-title">历史发布版本（支持一键回滚）</div>
      <a-table
        :data="versions"
        :loading="loadingVersions"
        :pagination="false"
        size="small"
        row-key="versionNo"
      >
        <template #columns>
          <a-table-column title="版本" data-index="versionNo" :width="72">
            <template #cell="{ record }">
              <a-tag :color="record.versionNo === publishedVersion ? 'arcoblue' : 'gray'" size="small">
                v{{ record.versionNo }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="变更说明" data-index="changeLog" />
          <a-table-column title="发布人" data-index="publishedBy" :width="90" />
          <a-table-column title="发布时间" data-index="publishedAt" :width="155" />
          <a-table-column title="操作" :width="84">
            <template #cell="{ record }">
              <a-popconfirm
                content="确定回滚到此版本并同步覆盖当前草稿与发布态？"
                @ok="doRollback(record.versionNo)"
              >
                <a-button
                  size="mini"
                  type="text"
                  :disabled="record.versionNo === publishedVersion"
                >
                  回滚
                </a-button>
              </a-popconfirm>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';
import type { ReportVersionItem } from '../../types/reportSpec';

const props = defineProps<{
  visible: boolean;
  reportId: string;
  shortCode?: string;
  publishedVersion?: number;
}>();

const emit = defineEmits<{
  (e: 'update:visible', v: boolean): void;
  (e: 'published', detail: any): void;
  (e: 'rolled-back', detail: any): void;
}>();

const changeLog = ref('');
const publishing = ref(false);
const loadingVersions = ref(false);
const versions = ref<ReportVersionItem[]>([]);

const publishedUrl = computed(() => {
  if (!props.shortCode) return '';
  return `${window.location.origin}${window.location.pathname}#/reports?r=${props.shortCode}`;
});

watch(
  () => props.visible,
  async (v) => {
    if (v && props.reportId) {
      await loadVersions();
    }
  }
);

async function loadVersions() {
  loadingVersions.value = true;
  try {
    const res = await dmpApi.listReportVersions(props.reportId);
    versions.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载历史版本失败');
  } finally {
    loadingVersions.value = false;
  }
}

async function doPublish() {
  publishing.value = true;
  try {
    const res = await dmpApi.publishReport(props.reportId, changeLog.value);
    changeLog.value = '';
    Message.success(`已发布至版本 v${res.publishedVersion}`);
    emit('published', res);
    await loadVersions();
  } catch (e: any) {
    Message.error(e.message || '发布失败');
  } finally {
    publishing.value = false;
  }
}

async function doRollback(ver: number) {
  try {
    const res = await dmpApi.rollbackReportVersion(props.reportId, ver);
    Message.success(`已回滚至版本 v${ver}`);
    emit('rolled-back', res);
    await loadVersions();
  } catch (e: any) {
    Message.error(e.message || '回滚失败');
  }
}

async function copyUrl() {
  if (!publishedUrl.value) return;
  try {
    await navigator.clipboard.writeText(publishedUrl.value);
    Message.success('已复制发布态只读分享链接');
  } catch {
    Message.info(publishedUrl.value);
  }
}

function openPublished() {
  if (!props.shortCode) return;
  emit('update:visible', false);
  window.location.hash = `#/reports?r=${props.shortCode}`;
}
</script>

<style scoped>
.pub-section-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--color-text-1);
}
.pub-desc {
  font-size: 12px;
  color: var(--color-text-3);
  margin-top: 4px;
}
.pub-link-box {
  margin-top: 14px;
  padding: 10px 12px;
  background: var(--color-fill-1);
  border: 1px solid var(--color-border-2);
  border-radius: 8px;
}
.pub-link-label {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  margin-bottom: 6px;
}
.pub-link-row {
  display: flex;
  gap: 8px;
}
</style>
