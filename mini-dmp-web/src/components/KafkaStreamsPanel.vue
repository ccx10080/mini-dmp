<template>
  <a-space direction="vertical" fill size="large">
    <!-- KPI 概览 -->
    <a-row :gutter="16">
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">Kafka 流任务数</div>
            <div class="dmp-kpi-value">{{ jobs.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(22, 93, 255, 0.1); color: #165dff"><icon-thunderbolt /></div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">运行中 Jet Job</div>
            <div class="dmp-kpi-value" style="color: #00b42a">{{ runningCount }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(0, 180, 42, 0.1); color: #00b42a"><icon-play-circle /></div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">累计入仓消息</div>
            <div class="dmp-kpi-value">{{ totalIngested.toLocaleString() }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(114, 46, 209, 0.1); color: #722ed1"><icon-storage /></div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">流计算引擎</div>
            <div class="dmp-kpi-value" style="font-size: 16px">Hazelcast Jet 5.5</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(15, 198, 194, 0.12); color: #0fc6c2"><icon-apps /></div>
        </div>
      </a-col>
    </a-row>

    <!-- 流任务列表 -->
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px">
        <div>
          <div class="dmp-section-title" style="margin-bottom: 2px">Kafka → DuckDB ODS 实时流任务（Hazelcast Jet）</div>
          <div style="font-size: 12px; color: var(--dmp-text-secondary)">
            基于 Hazelcast Jet <code>KafkaSources</code> 微批消费 JSON 消息写入 DuckDB ODS；无外部 Broker 时可直接点「Jet 模拟流演练」端到端验证。
          </div>
        </div>
        <a-space>
          <a-button size="small" :loading="loading" @click="loadJobs">刷新</a-button>
          <a-button type="primary" size="small" @click="openDrawer(null)">+ 新建 Kafka 流任务</a-button>
        </a-space>
      </div>

      <a-table :data="jobs" :loading="loading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="流任务" :width="210">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.job_name }}</div>
              <div style="font-size: 11px; color: var(--dmp-text-secondary)"><code>{{ record.job_code }}</code></div>
            </template>
          </a-table-column>
          <a-table-column title="流向（Kafka Topic → DuckDB ODS）">
            <template #cell="{ record }">
              <div style="font-family: ui-monospace, monospace; font-size: 12px">
                {{ record.kafka_ds_code }} / <b>{{ record.topic }}</b>
                <span style="color: #165dff; margin: 0 4px">→</span>
                {{ record.target_table }}
              </div>
              <div style="font-size: 11px; color: var(--dmp-text-secondary)">
                CG: {{ record.consumer_group }} · Offset: {{ record.auto_offset_reset }} · Batch: {{ record.batch_size }}
              </div>
            </template>
          </a-table-column>
          <a-table-column title="Jet 状态" :width="115">
            <template #cell="{ record }">
              <a-tag :color="statusColor(record.status)" bordered size="small">{{ record.status }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="累计入仓" :width="105">
            <template #cell="{ record }">
              <strong style="font-variant-numeric: tabular-nums">{{ Number(record.ingested_rows || 0).toLocaleString() }}</strong> 条
            </template>
          </a-table-column>
          <a-table-column title="最近状态说明" data-index="last_message" ellipsis tooltip />
          <a-table-column title="操作" :width="210">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button
                  v-if="record.status !== 'RUNNING'"
                  size="mini"
                  type="primary"
                  :loading="actingCode === record.job_code"
                  @click="startJob(record.job_code)"
                >
                  启动
                </a-button>
                <a-button
                  v-else
                  size="mini"
                  status="warning"
                  :loading="actingCode === record.job_code"
                  @click="stopJob(record.job_code)"
                >
                  停止
                </a-button>
                <a-button
                  size="mini"
                  type="outline"
                  :loading="simCode === record.job_code"
                  @click="simulateJob(record.job_code)"
                >
                  模拟演练
                </a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="openPreview(record)">预览 ODS</a-doption>
                    <a-doption @click="openDrawer(record)">编辑任务</a-doption>
                    <a-doption style="color: #f53f3f" @click="confirmDeleteJob(record)">删除任务</a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 新建/编辑抽屉 -->
    <a-drawer v-model:visible="drawerVisible" :title="isEdit ? `编辑 Kafka 流任务 · ${form.jobCode}` : '新建 Kafka 流任务'" :width="540" :footer="false">
      <a-form :model="form" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="任务编码" required>
              <a-input v-model="form.jobCode" :disabled="isEdit" placeholder="如 kafka_orders_ods" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="任务名称" required>
              <a-input v-model="form.jobName" placeholder="订单事件流实时入仓" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="Kafka 数据源" required>
          <a-select v-model="form.kafkaDsCode" allow-create placeholder="选择或输入 Kafka 数据源编码">
            <a-option v-for="ds in kafkaDatasources" :key="ds.code" :value="ds.code">
              {{ ds.name }} ({{ ds.code }})
            </a-option>
          </a-select>
          <template #extra>请先在「数据源管理」中新增 Apache Kafka 类型数据源</template>
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="订阅 Topic" required>
              <a-input v-model="form.topic" placeholder="如 ods_trade_events" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="Consumer Group" required>
              <a-input v-model="form.consumerGroup" placeholder="mini-dmp-jet-cg" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="目标 DuckDB ODS 表名" required>
          <a-input v-model="form.targetTable" placeholder="如 ods.ods_kafka_trade_events" />
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="起始 Offset 策略">
              <a-select v-model="form.autoOffsetReset">
                <a-option value="latest">latest（从最新消费）</a-option>
                <a-option value="earliest">earliest（从最早回溯）</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="微批落库行数 (Batch Size)">
              <a-input-number v-model="form.batchSize" :min="1" :max="5000" />
            </a-form-item>
          </a-col>
        </a-row>
        <div style="display: flex; justify-content: flex-end; gap: 8px; margin-top: 16px">
          <a-button size="small" @click="drawerVisible = false">取消</a-button>
          <a-button type="primary" size="small" :loading="saving" @click="saveJob">保存任务</a-button>
        </div>
      </a-form>
    </a-drawer>

    <!-- ODS 实时入仓数据预览抽屉 -->
    <a-drawer v-model:visible="previewVisible" :title="`ODS 实时入仓预览 · ${previewTitle}`" :width="860" :footer="false">
      <div style="margin-bottom: 10px; display: flex; justify-content: space-between; align-items: center">
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          展示最近落入 DuckDB 的 {{ previewRows.length }} 条消息（可通过 DuckDB <code>json_extract_string(payload_json, '$.order_id')</code> 直接建视图分析）
        </span>
        <a-button size="mini" :loading="previewLoading" @click="reloadPreview">刷新数据</a-button>
      </div>
      <a-table :data="previewRows" :loading="previewLoading" :pagination="{ pageSize: 10 }" size="small" :bordered="{ wrapper: true, cell: false }" :scroll="{ x: 'max-content' }">
        <template #columns>
          <a-table-column title="Partition" data-index="kafka_partition" :width="85" />
          <a-table-column title="Offset" data-index="kafka_offset" :width="85" />
          <a-table-column title="Key" data-index="kafka_key" :width="150" />
          <a-table-column title="Payload JSON" data-index="payload_json" ellipsis tooltip />
          <a-table-column title="入仓时间" data-index="ingested_at" :width="180" />
        </template>
      </a-table>
    </a-drawer>
  </a-space>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const props = defineProps<{ datasources: any[] }>();

const jobs = ref<any[]>([]);
const loading = ref(false);
const actingCode = ref('');
const simCode = ref('');
const drawerVisible = ref(false);
const isEdit = ref(false);
const saving = ref(false);

const previewVisible = ref(false);
const previewJobCode = ref('');
const previewTitle = ref('');
const previewRows = ref<any[]>([]);
const previewLoading = ref(false);

const form = reactive({
  jobCode: '',
  jobName: '',
  kafkaDsCode: '',
  topic: '',
  consumerGroup: 'mini-dmp-jet-cg',
  targetTable: 'ods.ods_kafka_events',
  autoOffsetReset: 'latest',
  batchSize: 100,
});

const kafkaDatasources = computed(() =>
  (props.datasources || []).filter((d) => String(d.engine_type || '').toLowerCase() === 'kafka')
);

const runningCount = computed(() => jobs.value.filter((j) => j.status === 'RUNNING').length);
const totalIngested = computed(() => jobs.value.reduce((s, j) => s + Number(j.ingested_rows || 0), 0));

function statusColor(st: string) {
  if (st === 'RUNNING') return 'green';
  if (st === 'FAILED') return 'red';
  if (st === 'STARTING') return 'arcoblue';
  return 'gray';
}

async function loadJobs() {
  loading.value = true;
  try {
    jobs.value = (await dmpApi.listKafkaStreamJobs()).items || [];
  } catch (e: any) {
    Message.error(e.message || '加载 Kafka 流任务失败');
  } finally {
    loading.value = false;
  }
}

function openDrawer(record: any | null) {
  if (record) {
    isEdit.value = true;
    form.jobCode = record.job_code;
    form.jobName = record.job_name;
    form.kafkaDsCode = record.kafka_ds_code;
    form.topic = record.topic;
    form.consumerGroup = record.consumer_group;
    form.targetTable = record.target_table;
    form.autoOffsetReset = record.auto_offset_reset || 'latest';
    form.batchSize = Number(record.batch_size || 100);
  } else {
    isEdit.value = false;
    Object.assign(form, {
      jobCode: '',
      jobName: '',
      kafkaDsCode: kafkaDatasources.value[0]?.code || 'ds_kafka_demo',
      topic: 'ods_trade_events',
      consumerGroup: 'mini-dmp-jet-cg',
      targetTable: 'ods.ods_kafka_events',
      autoOffsetReset: 'latest',
      batchSize: 100,
    });
  }
  drawerVisible.value = true;
}

async function saveJob() {
  if (!form.jobCode.trim() || !form.topic.trim() || !form.kafkaDsCode.trim()) {
    Message.warning('请填写任务编码、Kafka 数据源和 Topic');
    return;
  }
  saving.value = true;
  try {
    await dmpApi.saveKafkaStreamJob({ ...form });
    Message.success('Kafka 流任务已保存');
    drawerVisible.value = false;
    await loadJobs();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    saving.value = false;
  }
}

async function startJob(code: string) {
  actingCode.value = code;
  try {
    await dmpApi.startKafkaStreamJob(code);
    Message.success(`Hazelcast Jet 流任务 ${code} 已启动`);
    await loadJobs();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    actingCode.value = '';
  }
}

async function stopJob(code: string) {
  actingCode.value = code;
  try {
    await dmpApi.stopKafkaStreamJob(code);
    Message.info(`已停止流任务 ${code}`);
    await loadJobs();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    actingCode.value = '';
  }
}

async function simulateJob(code: string) {
  simCode.value = code;
  try {
    const res = await dmpApi.simulateKafkaStreamJob(code, 50);
    Message.success(res.message || `Jet 模拟流演练完成，写入 ${res.writtenRows} 条`);
    await loadJobs();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    simCode.value = '';
  }
}

async function openPreview(record: any) {
  previewJobCode.value = record.job_code;
  previewTitle.value = `${record.job_name} (${record.target_table})`;
  previewVisible.value = true;
  await reloadPreview();
}

async function reloadPreview() {
  if (!previewJobCode.value) return;
  previewLoading.value = true;
  try {
    previewRows.value = (await dmpApi.previewKafkaStreamTarget(previewJobCode.value, 30)).items || [];
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    previewLoading.value = false;
  }
}

async function deleteJob(code: string) {
  try {
    await dmpApi.deleteKafkaStreamJob(code);
    Message.success(`已删除流任务 ${code}`);
    await loadJobs();
  } catch (e: any) {
    Message.error(e.message);
  }
}

function confirmDeleteJob(record: any) {
  Modal.warning({
    title: `确认删除 Kafka 流任务 · ${record.job_code}`,
    content: `将停止并移除流任务「${record.job_name}」，已写入 DuckDB 的历史数据不会删除。`,
    hideCancel: false,
    okText: '确认删除',
    cancelText: '取消',
    okButtonProps: { status: 'danger' },
    onOk: () => deleteJob(record.job_code),
  });
}

onMounted(loadJobs);
</script>
