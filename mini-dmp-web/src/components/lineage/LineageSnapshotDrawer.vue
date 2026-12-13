<template>
  <a-drawer
    :visible="visible"
    :width="820"
    title="血缘版本快照、时序回溯与版本 Diff 对比"
    :footer="false"
    @cancel="emit('update:visible', false)"
  >
    <a-tabs v-model:active-key="activeTab" size="small" @change="onTabChange">
      <!-- Tab 1: 版本快照列表与时序回溯 -->
      <a-tab-pane key="SNAPSHOTS" title="版本快照与时序回溯">
        <div class="snap-create-box">
          <a-space wrap size="small" style="width: 100%">
            <a-input
              v-model="createForm.snapshotName"
              size="small"
              style="width: 240px"
              placeholder="快照名称（留空自动按时间命名）"
            />
            <a-select v-model="createForm.triggerType" size="small" style="width: 150px">
              <a-option value="MANUAL">手动留存 (MANUAL)</a-option>
              <a-option value="PRE_RELEASE">发布前基线 (PRE_RELEASE)</a-option>
              <a-option value="AUTO_SYNC">同步归档 (AUTO_SYNC)</a-option>
            </a-select>
            <a-input
              v-model="createForm.note"
              size="small"
              style="width: 200px"
              placeholder="备注说明（可选）"
            />
            <a-button type="primary" size="small" :loading="capturing" @click="captureNewSnapshot">
              采集当前快照
            </a-button>
          </a-space>
        </div>

        <a-table
          :data="snapshots"
          :loading="loadingSnapshots"
          :pagination="{ pageSize: 8 }"
          size="small"
          :bordered="{ wrapper: true }"
        >
          <template #columns>
            <a-table-column title="快照编码" data-index="snapshotCode" :width="165">
              <template #cell="{ record }">
                <code class="snap-mono">{{ record.snapshotCode }}</code>
              </template>
            </a-table-column>
            <a-table-column title="快照名称" data-index="snapshotName" ellipsis tooltip />
            <a-table-column title="触发" data-index="triggerType" :width="108">
              <template #cell="{ record }">
                <a-tag size="small" :color="triggerColor(record.triggerType)" bordered>
                  {{ record.triggerType }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="节点 / 边" :width="94">
              <template #cell="{ record }">
                <span>{{ record.nodeCount }} / {{ record.edgeCount }}</span>
              </template>
            </a-table-column>
            <a-table-column title="采集时间" data-index="createdAt" :width="148" />
            <a-table-column title="操作" :width="168">
              <template #cell="{ record }">
                <a-space size="mini">
                  <a-button size="mini" type="primary" @click="timeTravelTo(record)">
                    回溯图谱
                  </a-button>
                  <a-button size="mini" type="outline" @click="quickDiffWithLive(record.id)">
                    对比实时
                  </a-button>
                </a-space>
              </template>
            </a-table-column>
          </template>
        </a-table>
      </a-tab-pane>

      <!-- Tab 2: 血缘版本 Diff 对比 -->
      <a-tab-pane key="DIFF" title="血缘版本 Diff 对比">
        <div class="snap-create-box">
          <a-space wrap size="small">
            <span class="snap-label">基线版本：</span>
            <a-select v-model="diffForm.baseSnapshotId" size="small" style="width: 245px" placeholder="选择基线快照">
              <a-option v-for="s in snapshots" :key="s.id" :value="s.id">
                {{ s.snapshotName }} ({{ s.snapshotCode }})
              </a-option>
            </a-select>
            <span class="snap-label">目标版本：</span>
            <a-select v-model="diffForm.targetSnapshotId" size="small" style="width: 245px" placeholder="默认与当前实时血缘对比">
              <a-option :value="0">当前实时血缘 (LIVE)</a-option>
              <a-option v-for="s in snapshots" :key="s.id" :value="s.id">
                {{ s.snapshotName }} ({{ s.snapshotCode }})
              </a-option>
            </a-select>
            <a-button type="primary" size="small" :loading="diffing" @click="runDiff">
              执行 Diff 对比
            </a-button>
          </a-space>
        </div>

        <div v-if="diffResult">
          <!-- Diff 汇总 KPI -->
          <div class="snap-diff-kpi">
            <div class="snap-kpi-box is-add">
              <div class="snap-kpi-title">新增血缘边</div>
              <div class="snap-kpi-val">+{{ diffResult.summary.addedEdgeCount }}</div>
              <div class="snap-kpi-sub">新增节点 +{{ diffResult.summary.addedNodeCount }}</div>
            </div>
            <div class="snap-kpi-box is-del">
              <div class="snap-kpi-title">删除血缘边</div>
              <div class="snap-kpi-val">-{{ diffResult.summary.removedEdgeCount }}</div>
              <div class="snap-kpi-sub">消失节点 -{{ diffResult.summary.removedNodeCount }}</div>
            </div>
            <div class="snap-kpi-box is-mod">
              <div class="snap-kpi-title">转换逻辑变更边</div>
              <div class="snap-kpi-val">~{{ diffResult.summary.modifiedEdgeCount }}</div>
              <div class="snap-kpi-sub">SQL / 转换类型 / 作业变更</div>
            </div>
            <div class="snap-kpi-box">
              <div class="snap-kpi-title">未变化血缘边</div>
              <div class="snap-kpi-val">{{ diffResult.summary.unchangedEdgeCount }}</div>
              <div class="snap-kpi-sub">{{ diffResult.summary.hasDrift ? '检出拓扑漂移' : '拓扑完全一致' }}</div>
            </div>
          </div>

          <a-radio-group v-model="diffFilter" type="button" size="mini" style="margin-bottom: 10px">
            <a-radio value="ALL">全部变更 ({{ combinedDiffRows.length }})</a-radio>
            <a-radio value="ADDED">新增 ({{ diffResult.addedEdges.length }})</a-radio>
            <a-radio value="REMOVED">删除 ({{ diffResult.removedEdges.length }})</a-radio>
            <a-radio value="MODIFIED">逻辑变更 ({{ diffResult.modifiedEdges.length }})</a-radio>
          </a-radio-group>

          <a-table
            :data="filteredDiffRows"
            :pagination="{ pageSize: 8 }"
            size="small"
            :bordered="{ wrapper: true }"
          >
            <template #columns>
              <a-table-column title="变更" :width="84">
                <template #cell="{ record }">
                  <a-tag
                    size="small"
                    :color="record.diffType === 'ADDED' ? 'green' : record.diffType === 'REMOVED' ? 'red' : 'orange'"
                  >
                    {{ record.diffType === 'ADDED' ? '+新增' : record.diffType === 'REMOVED' ? '-删除' : '~变更' }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="层级" data-index="lineage_level" :width="78" />
              <a-table-column title="上游节点" data-index="upstream_id" ellipsis tooltip />
              <a-table-column title="下游节点" data-index="downstream_id" ellipsis tooltip />
              <a-table-column title="变更详情（转换逻辑 / 作业）" ellipsis tooltip>
                <template #cell="{ record }">
                  <template v-if="record.diffType === 'MODIFIED'">
                    <div class="snap-mod-detail">
                      <span class="snap-before">{{ record.beforeTransformType }}: {{ record.beforeTransformSql || record.beforeSourceJob || '-' }}</span>
                      <span style="margin: 0 4px">→</span>
                      <span class="snap-after">{{ record.afterTransformType }}: {{ record.afterTransformSql || record.afterSourceJob || '-' }}</span>
                    </div>
                  </template>
                  <template v-else>
                    <code class="snap-mono">{{ record.transform_type || 'DIRECT' }} · {{ record.transform_sql || record.source_job || '-' }}</code>
                  </template>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>

        <div v-else class="snap-empty">
          请先采集至少一个血缘快照，然后选择基线与目标版本执行 Diff 对比。
        </div>
      </a-tab-pane>
    </a-tabs>
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  initialTab?: 'SNAPSHOTS' | 'DIFF';
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
  (e: 'time-travel', snapshot: { id: number; snapshotCode: string; snapshotName: string; createdAt: string }): void;
}>();

const activeTab = ref<'SNAPSHOTS' | 'DIFF'>('SNAPSHOTS');
const loadingSnapshots = ref(false);
const capturing = ref(false);
const diffing = ref(false);

const snapshots = ref<Array<{
  id: number;
  snapshotCode: string;
  snapshotName: string;
  triggerType: string;
  createdBy: string;
  nodeCount: number;
  edgeCount: number;
  note: string;
  createdAt: string;
}>>([]);

const createForm = reactive({
  snapshotName: '',
  triggerType: 'MANUAL',
  note: '',
});

const diffForm = reactive({
  baseSnapshotId: undefined as number | undefined,
  targetSnapshotId: 0,
});

const diffResult = ref<any>(null);
const diffFilter = ref<'ALL' | 'ADDED' | 'REMOVED' | 'MODIFIED'>('ALL');

const combinedDiffRows = computed(() => {
  if (!diffResult.value) return [];
  return [
    ...(diffResult.value.addedEdges || []),
    ...(diffResult.value.removedEdges || []),
    ...(diffResult.value.modifiedEdges || []),
  ];
});

const filteredDiffRows = computed(() => {
  if (diffFilter.value === 'ALL') return combinedDiffRows.value;
  return combinedDiffRows.value.filter((r: any) => r.diffType === diffFilter.value);
});

watch(
  () => props.visible,
  async (v) => {
    if (!v) return;
    if (props.initialTab) activeTab.value = props.initialTab;
    await loadSnapshots();
    if (activeTab.value === 'DIFF' && diffForm.baseSnapshotId) {
      await runDiff();
    }
  }
);

function triggerColor(t?: string) {
  if (t === 'PRE_RELEASE') return 'purple';
  if (t === 'AUTO_SYNC') return 'arcoblue';
  return 'green';
}

async function loadSnapshots() {
  loadingSnapshots.value = true;
  try {
    const res = await dmpApi.listLineageSnapshots(30);
    snapshots.value = res.items || [];
    if (!diffForm.baseSnapshotId && snapshots.value.length) {
      diffForm.baseSnapshotId = snapshots.value[0].id;
    }
  } catch (e: any) {
    Message.error(e.message || '加载血缘快照失败');
  } finally {
    loadingSnapshots.value = false;
  }
}

async function captureNewSnapshot() {
  capturing.value = true;
  try {
    const res = await dmpApi.captureLineageSnapshot({
      snapshotName: createForm.snapshotName || undefined,
      triggerType: createForm.triggerType,
      note: createForm.note || undefined,
    });
    Message.success(`快照采集成功：${res.snapshotName}（${res.nodeCount} 节点 / ${res.edgeCount} 条边）`);
    createForm.snapshotName = '';
    createForm.note = '';
    await loadSnapshots();
  } catch (e: any) {
    Message.error(e.message || '采集血缘快照失败');
  } finally {
    capturing.value = false;
  }
}

async function runDiff() {
  if (!diffForm.baseSnapshotId) {
    Message.warning('请先选择基线快照');
    return;
  }
  diffing.value = true;
  try {
    const targetId = diffForm.targetSnapshotId && diffForm.targetSnapshotId > 0 ? diffForm.targetSnapshotId : undefined;
    diffResult.value = await dmpApi.diffLineageSnapshots(diffForm.baseSnapshotId, targetId);
  } catch (e: any) {
    Message.error(e.message || '执行版本 Diff 失败');
  } finally {
    diffing.value = false;
  }
}

async function quickDiffWithLive(snapshotId: number) {
  diffForm.baseSnapshotId = snapshotId;
  diffForm.targetSnapshotId = 0;
  activeTab.value = 'DIFF';
  await runDiff();
}

function timeTravelTo(snap: { id: number; snapshotCode: string; snapshotName: string; createdAt: string }) {
  emit('update:visible', false);
  emit('time-travel', snap);
}

async function onTabChange(key: string | number) {
  if (key === 'DIFF' && diffForm.baseSnapshotId && !diffResult.value) {
    await runDiff();
  }
}
</script>

<style scoped>
.snap-create-box {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 12px;
}
.snap-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.snap-mono {
  font-family: ui-monospace, monospace;
  font-size: 11.5px;
}
.snap-diff-kpi {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}
.snap-kpi-box {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.snap-kpi-box.is-add { border-left: 3px solid #00b42a; }
.snap-kpi-box.is-del { border-left: 3px solid #f53f3f; }
.snap-kpi-box.is-mod { border-left: 3px solid #ff7d00; }
.snap-kpi-title {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.snap-kpi-val {
  font-size: 20px;
  font-weight: 700;
  margin: 2px 0;
}
.snap-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.snap-mod-detail {
  font-family: ui-monospace, monospace;
  font-size: 11px;
}
.snap-before {
  color: #f53f3f;
  text-decoration: line-through;
}
.snap-after {
  color: #00b42a;
  font-weight: 600;
}
.snap-empty {
  padding: 36px 0;
  text-align: center;
  color: var(--dmp-text-secondary);
  font-size: 12.5px;
}
</style>
