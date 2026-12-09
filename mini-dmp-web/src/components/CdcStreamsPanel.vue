<template>
  <a-space direction="vertical" fill size="large">
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px">
        <a-space>
          <strong style="font-size: 14px">实时 CDC 同步通道（Oracle LogMiner / ORA_ROWSCN / MySQL / PG）</strong>
          <a-tag v-if="hasRunning" color="green" bordered>实时轮询中 · 自动刷新</a-tag>
        </a-space>
        <a-space>
          <a-button size="small" @click="openOracleGuide">Oracle 开启指引</a-button>
          <a-button size="small" @click="loadStreams">刷新</a-button>
          <a-button type="primary" size="small" @click="openModal()">+ 新建 CDC 通道</a-button>
        </a-space>
      </div>

      <a-table :data="streams" :loading="loading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="CDC 通道名称" :width="220">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.stream_name }}</div>
              <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.stream_code }}</div>
            </template>
          </a-table-column>
          <a-table-column title="捕获引擎" :width="145">
            <template #cell="{ record }">
              <a-tag :color="sourceColor(record.source_type)" bordered size="small">
                {{ sourceLabel(record.source_type) }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="实时链路（源表 → DuckDB 镜像表）">
            <template #cell="{ record }">
              <span style="font-family: ui-monospace, monospace; font-size: 12px">
                {{ record.source_schema }}.{{ record.source_table }}
                <strong style="color: var(--dmp-accent); margin: 0 4px">→</strong>
                {{ record.target_table }}
              </span>
            </template>
          </a-table-column>
          <a-table-column title="状态" :width="95">
            <template #cell="{ record }">
              <a-tag :color="record.status === 'RUNNING' ? 'green' : 'gray'" size="small">
                {{ record.status === 'RUNNING' ? '● RUNNING' : 'STOPPED' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="当前 SCN / 位点" :width="120">
            <template #cell="{ record }">
              <code style="font-size: 12px">{{ record.last_offset }}</code>
            </template>
          </a-table-column>
          <a-table-column title="累计变更 (I / U / D)" :width="150">
            <template #cell="{ record }">
              <span style="color: #00b42a; font-weight: 600">+{{ record.total_inserts }}</span>
              /
              <span style="color: #165dff; font-weight: 600">~{{ record.total_updates }}</span>
              /
              <span style="color: #f53f3f; font-weight: 600">-{{ record.total_deletes }}</span>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="200">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button
                  v-if="record.status !== 'RUNNING'"
                  size="mini"
                  type="primary"
                  @click="startStream(record.stream_code)"
                >
                  启动
                </a-button>
                <a-button
                  v-else
                  size="mini"
                  status="warning"
                  @click="stopStream(record.stream_code)"
                >
                  停止
                </a-button>
                <a-button size="mini" type="outline" :loading="pollingCode === record.stream_code" @click="pollOnce(record.stream_code)">
                  拉取
                </a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="viewEvents(record)">查看事件流</a-doption>
                    <a-doption @click="openModal(record)">编辑配置</a-doption>
                    <a-doption style="color: #f53f3f" @click="confirmDeleteStream(record)">删除通道</a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 实时变更事件明细 -->
    <div v-if="activeEventStream" class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 10px">
        <a-space>
          <strong>实时变更事件流 · {{ activeEventStream.stream_name }}</strong>
          <span style="font-size: 12px; color: var(--dmp-text-secondary)">
            目标镜像表：<code>{{ activeEventStream.target_table }}</code>（支持多环境 Schema 自动隔离）
          </span>
        </a-space>
        <a-button size="mini" @click="loadEvents(activeEventStream.stream_code)">刷新事件</a-button>
      </div>
      <a-table :data="events" :pagination="{ pageSize: 10 }" size="mini" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="事件 ID" data-index="id" :width="75" />
          <a-table-column title="操作类型" :width="95">
            <template #cell="{ record }">
              <a-tag :color="record.op_type === 'INSERT' ? 'green' : record.op_type === 'UPDATE' ? 'arcoblue' : 'red'" size="small">
                {{ record.op_type }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="SCN / 位点" data-index="offset_pos" :width="125" />
          <a-table-column title="主键值" data-index="pk_value" :width="130" />
          <a-table-column title="变更载荷 (JSON)" data-index="payload_json" :ellipsis="true" :tooltip="true" />
          <a-table-column title="捕获时间" data-index="event_time" :width="175" />
        </template>
      </a-table>
    </div>

    <!-- 新建/编辑 CDC 通道弹窗 -->
    <a-modal v-model:visible="modalVisible" :title="isEdit ? '编辑实时 CDC 通道' : '新建实时 CDC 通道'" :width="680" @ok="saveStream">
      <a-form :model="form" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="通道编码" required><a-input v-model="form.streamCode" :disabled="isEdit" placeholder="如 cdc_oracle_orders" /></a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="通道名称" required><a-input v-model="form.streamName" placeholder="如 Oracle 订单实时入仓" /></a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="CDC 捕获引擎" required>
              <a-select v-model="form.sourceType">
                <a-option value="ORACLE_LOGMINER">Oracle LogMiner（标准 Redo 日志）</a-option>
                <a-option value="ORACLE_SCN">Oracle ORA_ROWSCN（零 DBA 权限）</a-option>
                <a-option value="ORACLE_SIMULATOR">Oracle LogMiner 实时模拟器（演示）</a-option>
                <a-option value="MYSQL_BINLOG">MySQL 实时增量捕获</a-option>
                <a-option value="PG_LOGICAL">PostgreSQL 实时增量捕获</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="源数据源" required>
              <a-select v-model="form.sourceDsCode">
                <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">{{ ds.name }} ({{ ds.code }})</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="源 Schema / Owner"><a-input v-model="form.sourceSchema" placeholder="如 TRADE_CORE" /></a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="源表名" required><a-input v-model="form.sourceTable" placeholder="如 T_ORDER_MAIN" /></a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="主键列" required><a-input v-model="form.primaryKeyCol" placeholder="如 order_id" /></a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="目标 DuckDB 实时镜像表" required><a-input v-model="form.targetTable" placeholder="如 ods.ods_cdc_oracle_orders" /></a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="轮询间隔 (ms)"><a-input-number v-model="form.pollIntervalMs" :min="500" :max="60000" :step="500" /></a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="起始 SCN / 位点"><a-input v-model="form.lastOffset" placeholder="0 表示最新" /></a-form-item>
          </a-col>
        </a-row>
      </a-form>
    </a-modal>

    <!-- Oracle LogMiner 开启指引弹窗 -->
    <a-modal v-model:visible="guideVisible" title="Oracle 实时 CDC 接入指引（11g / 12c / 19c / 21c）" :width="720" :footer="false">
      <a-alert type="info" style="margin-bottom: 12px">
        支持 <strong>LogMiner（V$LOGMNR_CONTENTS 完整 I/U/D）</strong> 与 <strong>ORA_ROWSCN（零 DBA 特权增量）</strong> 双模式；连接真实 Oracle 时请将 <code>ojdbc11.jar</code> 放入启动类路径并在「数据源」中注册 <code>oracle</code> 类型数据源。
      </a-alert>
      <div style="font-size: 12px; margin-bottom: 8px">
        JDBC URL 示例：<code>{{ oracleGuide.jdbcUrlExample }}</code> · Driver：<code>{{ oracleGuide.driverClass }}</code>
      </div>
      <pre class="cdc-sql-box">{{ oracleGuide.setupSql }}</pre>
    </a-modal>
  </a-space>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

defineProps<{ datasources: any[] }>();

const streams = ref<any[]>([]);
const events = ref<any[]>([]);
const activeEventStream = ref<any | null>(null);
const loading = ref(false);
const pollingCode = ref('');
const modalVisible = ref(false);
const isEdit = ref(false);
const guideVisible = ref(false);
const oracleGuide = ref<any>({});
let timer: number | null = null;

const form = reactive({
  streamCode: '',
  streamName: '',
  sourceType: 'ORACLE_LOGMINER',
  sourceDsCode: 'ds_local_duckdb',
  sourceSchema: 'TRADE_CORE',
  sourceTable: '',
  primaryKeyCol: 'order_id',
  targetTable: 'ods.ods_cdc_oracle_orders',
  pollIntervalMs: 2000,
  lastOffset: '0',
});

const hasRunning = computed(() => streams.value.some((s) => s.status === 'RUNNING'));

function sourceLabel(t: string) {
  if (t === 'ORACLE_LOGMINER') return 'Oracle LogMiner';
  if (t === 'ORACLE_SCN') return 'Oracle ORA_ROWSCN';
  if (t === 'ORACLE_SIMULATOR') return 'Oracle LogMiner 演示';
  if (t === 'MYSQL_BINLOG') return 'MySQL CDC';
  if (t === 'PG_LOGICAL') return 'PostgreSQL CDC';
  return t;
}

function sourceColor(t: string) {
  if (t?.startsWith('ORACLE')) return 'orangered';
  if (t === 'MYSQL_BINLOG') return 'arcoblue';
  return 'purple';
}

async function loadStreams() {
  loading.value = true;
  try {
    streams.value = (await dmpApi.listCdcStreams()).items || [];
    if (!activeEventStream.value && streams.value.length) {
      activeEventStream.value = streams.value[0];
      await loadEvents(streams.value[0].stream_code);
    }
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    loading.value = false;
  }
}

async function loadEvents(code: string) {
  try {
    events.value = (await dmpApi.listCdcEvents(code)).items || [];
  } catch {
    events.value = [];
  }
}

async function viewEvents(record: any) {
  activeEventStream.value = record;
  await loadEvents(record.stream_code);
}

function openModal(record?: any) {
  if (record) {
    isEdit.value = true;
    form.streamCode = record.stream_code;
    form.streamName = record.stream_name;
    form.sourceType = record.source_type;
    form.sourceDsCode = record.source_ds_code;
    form.sourceSchema = record.source_schema;
    form.sourceTable = record.source_table;
    form.primaryKeyCol = record.primary_key_col;
    form.targetTable = record.target_table;
    form.pollIntervalMs = record.poll_interval_ms || 2000;
    form.lastOffset = record.last_offset || '0';
  } else {
    isEdit.value = false;
    Object.assign(form, {
      streamCode: `cdc_ora_${Date.now() % 1000}`,
      streamName: '',
      sourceType: 'ORACLE_LOGMINER',
      sourceDsCode: 'ds_local_duckdb',
      sourceSchema: 'TRADE_CORE',
      sourceTable: '',
      primaryKeyCol: 'order_id',
      targetTable: 'ods.ods_cdc_oracle_table',
      pollIntervalMs: 2000,
      lastOffset: '0',
    });
  }
  modalVisible.value = true;
}

async function saveStream() {
  try {
    await dmpApi.saveCdcStream({ ...form });
    modalVisible.value = false;
    Message.success('CDC 实时通道已保存');
    await loadStreams();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function deleteStream(code: string) {
  try {
    await dmpApi.deleteCdcStream(code);
    Message.success(`已删除 CDC 通道 ${code}`);
    if (activeEventStream.value?.stream_code === code) activeEventStream.value = null;
    await loadStreams();
  } catch (e: any) {
    Message.error(e.message);
  }
}

function confirmDeleteStream(record: any) {
  Modal.warning({
    title: `确认删除 CDC 通道 · ${record.stream_code}`,
    content: `将移除实时通道「${record.stream_name}」的配置与位点记录，目标 DuckDB 镜像表数据不受影响。`,
    hideCancel: false,
    okText: '确认删除',
    cancelText: '取消',
    okButtonProps: { status: 'danger' },
    onOk: () => deleteStream(record.stream_code),
  });
}

async function startStream(code: string) {
  try {
    await dmpApi.startCdcStream(code);
    Message.success(`已启动实时 CDC 捕获：${code}`);
    await loadStreams();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function stopStream(code: string) {
  try {
    await dmpApi.stopCdcStream(code);
    Message.info(`已停止 CDC 通道 ${code}（SCN 位点已保存）`);
    await loadStreams();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function pollOnce(code: string) {
  pollingCode.value = code;
  try {
    const res = await dmpApi.pollCdcStream(code);
    Message.success(res.message);
    await loadStreams();
    if (activeEventStream.value?.stream_code === code) {
      await loadEvents(code);
    }
  } catch (e: any) {
    Message.error(`捕获失败：${e.message}`);
  } finally {
    pollingCode.value = '';
  }
}

async function openOracleGuide() {
  try {
    oracleGuide.value = await dmpApi.getOracleCdcGuide();
    guideVisible.value = true;
  } catch (e: any) {
    Message.error(e.message);
  }
}

onMounted(() => {
  loadStreams();
  timer = window.setInterval(() => {
    if (hasRunning.value) {
      loadStreams();
      if (activeEventStream.value) loadEvents(activeEventStream.value.stream_code);
    }
  }, 3000);
});

onUnmounted(() => {
  if (timer) window.clearInterval(timer);
});
</script>

<style scoped>
.cdc-sql-box {
  margin: 0;
  padding: 12px 14px;
  border-radius: 8px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 12px;
  line-height: 1.55;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  overflow: auto;
  white-space: pre-wrap;
}
</style>
