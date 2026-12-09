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
            <div class="dmp-kpi-label">死信队列（DLQ）拦截</div>
            <div class="dmp-kpi-value" :style="{ color: totalDlq > 0 ? '#ff7d00' : undefined }">
              {{ totalDlq.toLocaleString() }}
            </div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(255, 125, 0, 0.12); color: #ff7d00"><icon-exclamation-circle /></div>
        </div>
      </a-col>
    </a-row>

    <!-- 流任务列表 -->
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px">
        <div>
          <div class="dmp-section-title" style="margin-bottom: 2px">Kafka → DuckDB ODS 实时流任务（Hazelcast Jet）</div>
          <div style="font-size: 12px; color: var(--dmp-text-secondary)">
            支持 JSON Path 拆列映射与强类型落库，解析失败/缺必填字段自动隔离至死信队列（DLQ）并支持修复重放。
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
              <div style="font-size: 11px; color: var(--dmp-text-secondary); display: flex; gap: 6px; align-items: center; flex-wrap: wrap; margin-top: 2px">
                <span>CG: {{ record.consumer_group }} · Batch: {{ record.batch_size }}</span>
                <a-tag v-if="record.write_mode === 'UPSERT'" size="small" color="purple" bordered>
                  UPSERT ({{ record.primary_key_col }})
                </a-tag>
                <a-tag v-if="(record.fieldMappings || []).length > 0" size="small" color="arcoblue" bordered>
                  拆列 {{ record.fieldMappings.length }} 字段
                </a-tag>
                <a-tag v-if="record.dlq_enabled !== false" size="small" color="green" bordered>DLQ</a-tag>
              </div>
            </template>
          </a-table-column>
          <a-table-column title="Jet 状态" :width="105">
            <template #cell="{ record }">
              <a-tag :color="statusColor(record.status)" bordered size="small">{{ record.status }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="累计入仓" :width="100">
            <template #cell="{ record }">
              <strong style="font-variant-numeric: tabular-nums">{{ Number(record.ingested_rows || 0).toLocaleString() }}</strong> 条
            </template>
          </a-table-column>
          <a-table-column title="死信 DLQ" :width="95">
            <template #cell="{ record }">
              <a-tag
                v-if="Number(record.dlq_rows || 0) > 0"
                color="orange"
                bordered
                style="cursor: pointer"
                @click="openDlqDrawer(record)"
              >
                {{ record.dlq_rows }} 条
              </a-tag>
              <a-button v-else size="mini" type="text" style="color: var(--dmp-text-secondary)" @click="openDlqDrawer(record)">
                0
              </a-button>
            </template>
          </a-table-column>
          <a-table-column title="最近状态说明" data-index="last_message" ellipsis tooltip />
          <a-table-column title="操作" :width="215">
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
                  @click="simulateJob(record.job_code, 30, 0)"
                >
                  模拟演练
                </a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="simulateJob(record.job_code, 25, 5)">含脏消息演练 (+5 DLQ)</a-doption>
                    <a-doption @click="openPreview(record)">预览 ODS 拆列结果</a-doption>
                    <a-doption @click="openDlqDrawer(record)">死信队列（DLQ）审计</a-doption>
                    <a-doption @click="openDrawer(record)">编辑任务与拆列映射</a-doption>
                    <a-doption style="color: #f53f3f" @click="confirmDeleteJob(record)">删除任务</a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 新建/编辑抽屉（含 JSON Path 拆列映射编辑器与 DLQ 开关） -->
    <a-drawer
      v-model:visible="drawerVisible"
      :title="isEdit ? `编辑 Kafka 流任务 · ${form.jobCode}` : '新建 Kafka 流任务'"
      :width="760"
      :footer="false"
    >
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
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="Kafka 数据源" required>
              <a-select v-model="form.kafkaDsCode" allow-create placeholder="选择或输入 Kafka 数据源编码">
                <a-option v-for="ds in kafkaDatasources" :key="ds.code" :value="ds.code">
                  {{ ds.name }} ({{ ds.code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="目标 DuckDB ODS 表名" required>
              <a-input v-model="form.targetTable" placeholder="如 ods.ods_kafka_trade_events" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="订阅 Topic" required>
              <a-input v-model="form.topic" placeholder="如 ods_trade_events" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="Consumer Group" required>
              <a-input v-model="form.consumerGroup" placeholder="mini-dmp-jet-cg" />
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="起始 Offset">
              <a-select v-model="form.autoOffsetReset">
                <a-option value="latest">latest</a-option>
                <a-option value="earliest">earliest</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="微批行数">
              <a-input-number v-model="form.batchSize" :min="1" :max="5000" />
            </a-form-item>
          </a-col>
        </a-row>

        <!-- JSON Path 拆列映射 -->
        <div style="margin-top: 8px; margin-bottom: 8px; display: flex; justify-content: space-between; align-items: center">
          <div>
            <span style="font-weight: 600; font-size: 13px">JSON Path 字段提取映射</span>
            <span style="font-size: 11.5px; color: var(--dmp-text-secondary); margin-left: 8px">
              支持嵌套路径 <code>$.user.city</code> 与数组下标 <code>$.items[0].sku</code>
            </span>
          </div>
          <a-space size="mini">
            <a-button size="mini" @click="applyTradeTemplate">加载交易示例模板</a-button>
            <a-button size="mini" type="outline" @click="addFieldRule">+ 添加字段</a-button>
          </a-space>
        </div>

        <a-table
          :data="form.fieldMappings"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
          style="margin-bottom: 14px"
        >
          <template #columns>
            <a-table-column title="JSON Path" :width="170">
              <template #cell="{ record }">
                <a-input v-model="record.jsonPath" size="mini" placeholder="$.order_id" />
              </template>
            </a-table-column>
            <a-table-column title="目标列名" :width="135">
              <template #cell="{ record }">
                <a-input v-model="record.targetCol" size="mini" placeholder="order_id" />
              </template>
            </a-table-column>
            <a-table-column title="类型" :width="115">
              <template #cell="{ record }">
                <a-select v-model="record.dataType" size="mini">
                  <a-option value="VARCHAR">VARCHAR</a-option>
                  <a-option value="BIGINT">BIGINT</a-option>
                  <a-option value="DOUBLE">DOUBLE</a-option>
                  <a-option value="BOOLEAN">BOOLEAN</a-option>
                  <a-option value="DATE">DATE</a-option>
                  <a-option value="TIMESTAMP">TIMESTAMP</a-option>
                </a-select>
              </template>
            </a-table-column>
            <a-table-column title="必填" :width="58">
              <template #cell="{ record }">
                <a-checkbox v-model="record.required" />
              </template>
            </a-table-column>
            <a-table-column title="默认值（非必填）">
              <template #cell="{ record }">
                <a-input v-model="record.defaultValue" size="mini" placeholder="可选" />
              </template>
            </a-table-column>
            <a-table-column title="删" :width="50">
              <template #cell="{ rowIndex }">
                <a-button size="mini" type="text" status="danger" @click="form.fieldMappings.splice(rowIndex, 1)">×</a-button>
              </template>
            </a-table-column>
          </template>
        </a-table>

        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="落仓写入模式">
              <a-radio-group v-model="form.writeMode" type="button" size="small">
                <a-radio value="APPEND">追加写入（APPEND）</a-radio>
                <a-radio value="UPSERT">主键幂等合并（UPSERT）</a-radio>
              </a-radio-group>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item v-if="form.writeMode === 'UPSERT'" label="幂等主键列（Primary Key）" required>
              <a-select v-model="form.primaryKeyCol" allow-create allow-search placeholder="选择拆列目标字段或 kafka_key">
                <a-option value="kafka_key">kafka_key</a-option>
                <a-option v-for="m in form.fieldMappings.filter((x) => x.targetCol.trim())" :key="m.targetCol" :value="m.targetCol">
                  {{ m.targetCol }} ({{ m.dataType }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="16">
          <a-col :span="12">
            <a-form-item label="保留原始 payload_json 列">
              <a-switch v-model="form.keepRawPayload" />
              <span style="font-size: 11.5px; color: var(--dmp-text-secondary); margin-left: 8px">便于后续溯源未拆列字段</span>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="启用死信队列（DLQ）容错隔离">
              <a-switch v-model="form.dlqEnabled" />
              <span style="font-size: 11.5px; color: var(--dmp-text-secondary); margin-left: 8px">脏消息入库审计，不阻断流任务</span>
            </a-form-item>
          </a-col>
        </a-row>

        <div style="display: flex; justify-content: flex-end; gap: 8px; margin-top: 14px; padding-top: 12px; border-top: 1px solid var(--dmp-border)">
          <a-button size="small" @click="drawerVisible = false">取消</a-button>
          <a-button type="primary" size="small" :loading="saving" @click="saveJob">保存任务</a-button>
        </div>
      </a-form>
    </a-drawer>

    <!-- ODS 实时入仓动态拆列预览抽屉 -->
    <a-drawer v-model:visible="previewVisible" :title="`ODS 实时入仓预览 · ${previewTitle}`" :width="960" :footer="false">
      <div style="margin-bottom: 10px; display: flex; justify-content: space-between; align-items: center">
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          展示最近落入 DuckDB 的 {{ previewRows.length }} 条消息（已自动按拆列 Schema 渲染全部字段）
        </span>
        <a-button size="mini" :loading="previewLoading" @click="reloadPreview">刷新数据</a-button>
      </div>
      <a-table
        :data="previewRows"
        :loading="previewLoading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
        :scroll="{ x: 'max-content' }"
      >
        <template #columns>
          <a-table-column
            v-for="col in previewColumns"
            :key="col"
            :title="col"
            :data-index="col"
            :width="col === 'payload_json' ? 280 : col === 'ingested_at' ? 180 : 125"
            ellipsis
            tooltip
          />
        </template>
      </a-table>
    </a-drawer>

    <!-- 死信队列（DLQ）审计与修复重放抽屉 -->
    <a-drawer
      v-model:visible="dlqVisible"
      :title="`死信队列（DLQ）审计与重放 · ${dlqJob ? dlqJob.job_code : ''}`"
      :width="920"
      :footer="false"
    >
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; flex-wrap: wrap; gap: 8px">
        <a-radio-group v-model="dlqStatusFilter" type="button" size="mini" @change="reloadDlq">
          <a-radio value="ALL">全部</a-radio>
          <a-radio value="PENDING">待处理 (PENDING)</a-radio>
          <a-radio value="REPLAYED">已重放 (REPLAYED)</a-radio>
        </a-radio-group>
        <a-space size="mini">
          <a-button size="mini" type="primary" :loading="dlqReplaying" @click="replayAllPending">重放全部待处理</a-button>
          <a-button size="mini" status="warning" @click="clearReplayedDlq">清理已重放</a-button>
          <a-button size="mini" :loading="dlqLoading" @click="reloadDlq">刷新</a-button>
        </a-space>
      </div>

      <a-table
        :data="dlqRecords"
        :loading="dlqLoading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="Offset" :width="90">
            <template #cell="{ record }">P{{ record.kafka_partition }}:{{ record.kafka_offset }}</template>
          </a-table-column>
          <a-table-column title="状态" :width="100">
            <template #cell="{ record }">
              <a-tag :color="record.status === 'REPLAYED' ? 'green' : 'orange'" bordered size="small">{{ record.status }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="异常原因" data-index="error_reason" :width="220" ellipsis tooltip />
          <a-table-column title="原始 Payload" ellipsis tooltip>
            <template #cell="{ record }">
              <code style="font-size: 11px">{{ record.raw_payload }}</code>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="115">
            <template #cell="{ record }">
              <a-button
                v-if="record.status !== 'REPLAYED'"
                size="mini"
                type="outline"
                @click="openFixModal(record)"
              >
                修复并重放
              </a-button>
              <span v-else style="font-size: 11px; color: var(--dmp-text-secondary)">已入仓</span>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-drawer>

    <!-- 单条死信修复重放弹窗 -->
    <a-modal
      v-model:visible="fixModalVisible"
      title="修复死信 Payload 并重放落仓"
      :width="640"
      ok-text="重放至 DuckDB"
      :ok-loading="fixSubmitting"
      @ok="submitFixReplay"
    >
      <div v-if="fixingRecord" style="margin-bottom: 10px; font-size: 12px; color: #f53f3f">
        原错误原因：{{ fixingRecord.error_reason }}
      </div>
      <a-textarea v-model="fixPayloadText" :auto-size="{ minRows: 5, maxRows: 12 }" style="font-family: ui-monospace, monospace; font-size: 12px" />
    </a-modal>
  </a-space>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const props = defineProps<{ datasources: any[] }>();

interface FieldRule {
  jsonPath: string;
  targetCol: string;
  dataType: string;
  required: boolean;
  defaultValue: string;
}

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

const dlqVisible = ref(false);
const dlqJob = ref<any>(null);
const dlqStatusFilter = ref('ALL');
const dlqLoading = ref(false);
const dlqReplaying = ref(false);
const dlqRecords = ref<any[]>([]);

const fixModalVisible = ref(false);
const fixingRecord = ref<any>(null);
const fixPayloadText = ref('');
const fixSubmitting = ref(false);

const form = reactive({
  jobCode: '',
  jobName: '',
  kafkaDsCode: '',
  topic: '',
  consumerGroup: 'mini-dmp-jet-cg',
  targetTable: 'ods.ods_kafka_events',
  autoOffsetReset: 'latest',
  batchSize: 100,
  fieldMappings: [] as FieldRule[],
  keepRawPayload: true,
  dlqEnabled: true,
  writeMode: 'APPEND',
  primaryKeyCol: '',
});

const kafkaDatasources = computed(() =>
  (props.datasources || []).filter((d) => String(d.engine_type || '').toLowerCase() === 'kafka')
);

const runningCount = computed(() => jobs.value.filter((j) => j.status === 'RUNNING').length);
const totalIngested = computed(() => jobs.value.reduce((s, j) => s + Number(j.ingested_rows || 0), 0));
const totalDlq = computed(() => jobs.value.reduce((s, j) => s + Number(j.dlq_rows || 0), 0));

const previewColumns = computed(() => {
  if (previewRows.value.length === 0) return ['kafka_partition', 'kafka_offset', 'kafka_key', 'payload_json', 'ingested_at'];
  return Object.keys(previewRows.value[0]);
});

function statusColor(st: string) {
  if (st === 'RUNNING') return 'green';
  if (st === 'FAILED') return 'red';
  if (st === 'STARTING') return 'arcoblue';
  return 'gray';
}

function addFieldRule() {
  form.fieldMappings.push({
    jsonPath: '$.',
    targetCol: '',
    dataType: 'VARCHAR',
    required: false,
    defaultValue: '',
  });
}

function applyTradeTemplate() {
  form.fieldMappings = [
    { jsonPath: '$.order_id', targetCol: 'order_id', dataType: 'VARCHAR', required: true, defaultValue: '' },
    { jsonPath: '$.store_id', targetCol: 'store_id', dataType: 'VARCHAR', required: false, defaultValue: '' },
    { jsonPath: '$.channel', targetCol: 'channel', dataType: 'VARCHAR', required: false, defaultValue: 'UNKNOWN' },
    { jsonPath: '$.pay_amt', targetCol: 'pay_amt', dataType: 'DOUBLE', required: true, defaultValue: '' },
    { jsonPath: '$.pay_date', targetCol: 'pay_date', dataType: 'DATE', required: false, defaultValue: '' },
  ];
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
    form.keepRawPayload = record.keep_raw_payload === undefined ? true : Boolean(record.keep_raw_payload);
    form.dlqEnabled = record.dlq_enabled === undefined ? true : Boolean(record.dlq_enabled);
    form.writeMode = record.write_mode || 'APPEND';
    form.primaryKeyCol = record.primary_key_col || '';
    form.fieldMappings = (record.fieldMappings || []).map((m: any) => ({
      jsonPath: m.jsonPath || '',
      targetCol: m.targetCol || '',
      dataType: m.dataType || 'VARCHAR',
      required: Boolean(m.required),
      defaultValue: m.defaultValue || '',
    }));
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
      keepRawPayload: true,
      dlqEnabled: true,
      writeMode: 'APPEND',
      primaryKeyCol: '',
      fieldMappings: [],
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
    await dmpApi.saveKafkaStreamJob({
      ...form,
      fieldMappings: form.fieldMappings.filter((m) => m.jsonPath.trim() && m.targetCol.trim()),
    });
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

async function simulateJob(code: string, count = 30, dirtyCount = 0) {
  simCode.value = code;
  try {
    const res = await dmpApi.simulateKafkaStreamJob(code, count, dirtyCount);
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

async function openDlqDrawer(record: any) {
  dlqJob.value = record;
  dlqStatusFilter.value = 'ALL';
  dlqVisible.value = true;
  await reloadDlq();
}

async function reloadDlq() {
  if (!dlqJob.value) return;
  dlqLoading.value = true;
  try {
    dlqRecords.value = (await dmpApi.listKafkaDlqRecords(dlqJob.value.job_code, dlqStatusFilter.value, 150)).items || [];
  } catch (e: any) {
    Message.error(`加载死信队列失败：${e.message}`);
  } finally {
    dlqLoading.value = false;
  }
}

async function replayAllPending() {
  if (!dlqJob.value) return;
  dlqReplaying.value = true;
  try {
    const res = await dmpApi.replayKafkaDlqRecords(dlqJob.value.job_code, {});
    Message.info(`重放完成：成功 ${res.replayedCount} 条，仍失败 ${res.failedCount} 条`);
    await Promise.all([reloadDlq(), loadJobs()]);
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    dlqReplaying.value = false;
  }
}

async function clearReplayedDlq() {
  if (!dlqJob.value) return;
  try {
    const res = await dmpApi.clearKafkaDlqRecords(dlqJob.value.job_code, 'REPLAYED');
    Message.success(`已清理 ${res.deletedCount} 条已重放死信记录`);
    await reloadDlq();
  } catch (e: any) {
    Message.error(e.message);
  }
}

function openFixModal(record: any) {
  fixingRecord.value = record;
  fixPayloadText.value = record.raw_payload || '';
  fixModalVisible.value = true;
}

async function submitFixReplay() {
  if (!dlqJob.value || !fixingRecord.value) return;
  fixSubmitting.value = true;
  try {
    const res = await dmpApi.replayKafkaDlqRecords(dlqJob.value.job_code, {
      dlqIds: [Number(fixingRecord.value.id)],
      overridePayload: fixPayloadText.value,
    });
    if (res.replayedCount > 0) {
      Message.success('死信消息已修复并重放落入 DuckDB ODS');
      fixModalVisible.value = false;
      await Promise.all([reloadDlq(), loadJobs()]);
    } else {
      const reason = res.errors?.[0]?.reason || '解析仍失败，请检查 JSON 格式与必填字段';
      Message.error(`重放失败：${reason}`);
      await reloadDlq();
    }
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    fixSubmitting.value = false;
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
