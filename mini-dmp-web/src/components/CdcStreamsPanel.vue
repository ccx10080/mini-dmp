<template>
  <a-space direction="vertical" fill size="large">
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px">
        <a-space>
          <strong style="font-size: 14px">实时 CDC 真日志通道（MySQL Binlog / PG 逻辑复制 / Oracle LogMiner · 支持全量快照 + 增量衔接）</strong>
          <a-tag v-if="hasRunning" color="green" bordered>实时日志捕获中 · 自动刷新</a-tag>
        </a-space>
        <a-space>
          <a-button size="small" @click="openOracleGuide">源库开启指引</a-button>
          <a-button size="small" @click="() => loadStreams(false)">刷新</a-button>
          <a-button type="primary" size="small" @click="openModal()">+ 新建 CDC 通道</a-button>
        </a-space>
      </div>

      <a-table :data="streams" :loading="loading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="CDC 通道名称" :width="210">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.stream_name }}</div>
              <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.stream_code }}</div>
            </template>
          </a-table-column>
          <a-table-column title="捕获引擎" :width="155">
            <template #cell="{ record }">
              <a-tag :color="sourceColor(record.source_type)" bordered size="small">
                {{ sourceLabel(record.source_type) }}
              </a-tag>
              <div v-if="record.source_type === 'PG_LOGICAL' && record.plugin_name" style="font-size: 11px; color: var(--dmp-text-muted); margin-top: 2px">
                {{ record.plugin_name }} · {{ record.slot_name || '-' }}
              </div>
              <div v-else-if="record.source_type === 'MYSQL_BINLOG' && record.server_id" style="font-size: 11px; color: var(--dmp-text-muted); margin-top: 2px">
                server_id={{ record.server_id }}
              </div>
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
          <a-table-column title="首次全量快照" :width="155">
            <template #cell="{ record }">
              <a-tag :color="snapshotColor(record.snapshot_status)" size="small">
                {{ snapshotLabel(record.snapshot_status, record.snapshot_mode) }}
              </a-tag>
              <div v-if="record.snapshot_rows > 0 || record.snapshot_anchor_offset" style="font-size: 11px; color: var(--dmp-text-muted); margin-top: 2px">
                {{ record.snapshot_rows || 0 }} 行
                <span v-if="record.snapshot_anchor_offset"> · 锚点 {{ record.snapshot_anchor_offset }}</span>
              </div>
            </template>
          </a-table-column>
          <a-table-column title="状态" :width="95">
            <template #cell="{ record }">
              <a-tag :color="record.status === 'RUNNING' ? 'green' : 'gray'" size="small">
                {{ record.status === 'RUNNING' ? '● RUNNING' : 'STOPPED' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="当前日志位点" :width="155">
            <template #cell="{ record }">
              <code style="font-size: 12px; word-break: break-all">{{ record.last_offset }}</code>
            </template>
          </a-table-column>
          <a-table-column title="累计变更 (I / U / D)" :width="145">
            <template #cell="{ record }">
              <span style="color: #00b42a; font-weight: 600">+{{ record.total_inserts }}</span>
              /
              <span style="color: #165dff; font-weight: 600">~{{ record.total_updates }}</span>
              /
              <span style="color: #f53f3f; font-weight: 600">-{{ record.total_deletes }}</span>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="195">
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
                    <a-doption @click="resetSnapshot(record)">重置全量快照</a-doption>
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
          <a-table-column title="操作类型" :width="105">
            <template #cell="{ record }">
              <a-tag :color="opColor(record.op_type)" size="small">
                {{ record.op_type }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="Binlog / LSN / SCN" data-index="offset_pos" :width="165" />
          <a-table-column title="主键值" data-index="pk_value" :width="130" />
          <a-table-column title="变更载荷 (JSON)" data-index="payload_json" :ellipsis="true" :tooltip="true" />
          <a-table-column title="捕获时间" data-index="event_time" :width="175" />
        </template>
      </a-table>
    </div>

    <!-- 新建/编辑 CDC 通道弹窗 -->
    <a-modal v-model:visible="modalVisible" :title="isEdit ? '编辑实时 CDC 通道' : '新建实时 CDC 通道'" :width="720" @ok="saveStream">
      <a-form :model="form" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="通道编码" required><a-input v-model="form.streamCode" :disabled="isEdit" placeholder="如 cdc_mysql_orders" /></a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="通道名称" required><a-input v-model="form.streamName" placeholder="如 MySQL 订单真 Binlog 实时入仓" /></a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="CDC 捕获引擎" required>
              <a-select v-model="form.sourceType">
                <a-option value="MYSQL_BINLOG">MySQL 真 Binlog v4（COM_BINLOG_DUMP）</a-option>
                <a-option value="PG_LOGICAL">PostgreSQL 逻辑复制（pgoutput / test_decoding）</a-option>
                <a-option value="ORACLE_LOGMINER">Oracle LogMiner（标准 Redo 日志）</a-option>
                <a-option value="ORACLE_SCN">Oracle ORA_ROWSCN（零 DBA 权限）</a-option>
                <a-option value="ORACLE_SIMULATOR">Oracle LogMiner 实时模拟器（演示）</a-option>
                <a-option value="JDBC_POLLING">通用 JDBC 水位线轮询（降级模式）</a-option>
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
            <a-form-item label="源库 / Schema"><a-input v-model="form.sourceSchema" placeholder="MySQL 库名或 PG schema" /></a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="源表名" required><a-input v-model="form.sourceTable" placeholder="如 t_order_main" /></a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="主键列" required><a-input v-model="form.primaryKeyCol" placeholder="如 order_id" /></a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="目标 DuckDB 实时镜像表" required><a-input v-model="form.targetTable" placeholder="如 ods.ods_cdc_orders" /></a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="首次同步策略">
              <a-select v-model="form.snapshotMode">
                <a-option value="INITIAL">全量快照 + 增量衔接</a-option>
                <a-option value="INCREMENTAL_ONLY">仅增量日志</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="快照批次大小">
              <a-input-number v-model="form.snapshotBatchSize" :min="100" :max="20000" :step="500" />
            </a-form-item>
          </a-col>
        </a-row>

        <!-- MySQL Binlog 专属参数 -->
        <a-row v-if="form.sourceType === 'MYSQL_BINLOG'" :gutter="12">
          <a-col :span="12">
            <a-form-item label="MySQL Slave Server ID">
              <a-input-number v-model="form.serverId" :min="1" :max="2147483647" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="起始 Binlog 位点（留 0 自动锚定）">
              <a-input v-model="form.lastOffset" placeholder="如 mysql-bin.000003:154" />
            </a-form-item>
          </a-col>
        </a-row>

        <!-- PostgreSQL 逻辑复制专属参数 -->
        <a-row v-if="form.sourceType === 'PG_LOGICAL'" :gutter="12">
          <a-col :span="8">
            <a-form-item label="逻辑复制槽（Slot Name）">
              <a-input v-model="form.slotName" placeholder="留空自动生成 dmp_cdc_*" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="Publication 名称">
              <a-input v-model="form.publicationName" placeholder="留空自动生成 dmp_pub_*" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="解码插件">
              <a-select v-model="form.pluginName">
                <a-option value="pgoutput">pgoutput（PG 10+ 内置）</a-option>
                <a-option value="test_decoding">test_decoding（文本插件）</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="轮询 / 拉取间隔 (ms)"><a-input-number v-model="form.pollIntervalMs" :min="500" :max="60000" :step="500" /></a-form-item>
          </a-col>
          <a-col v-if="form.sourceType !== 'MYSQL_BINLOG'" :span="12">
            <a-form-item label="起始位点（LSN / SCN，0 表示最新）"><a-input v-model="form.lastOffset" placeholder="如 0/16B3748 或 0" /></a-form-item>
          </a-col>
        </a-row>
      </a-form>
    </a-modal>

    <!-- 多源真日志 CDC 开启指引弹窗 -->
    <a-modal v-model:visible="guideVisible" title="真日志 CDC 源库开启指引（MySQL / PostgreSQL / Oracle）" :width="760" :footer="false">
      <a-alert type="info" style="margin-bottom: 12px">
        Mini-DMP 原生内置 <strong>MySQL Binlog v4 协议客户端</strong>、<strong>PostgreSQL 逻辑复制（pgoutput / test_decoding）</strong> 与 <strong>Oracle LogMiner</strong>，并支持 <strong>REPEATABLE READ 一致性全量快照 + 锚定位点增量无缝衔接</strong>。
      </a-alert>
      <a-tabs size="small" default-active-key="mysql">
        <a-tab-pane key="mysql" title="MySQL Binlog (5.7 / 8.0 / 8.4)">
          <pre class="cdc-sql-box">{{ oracleGuide.mysqlSetupSql || oracleGuide.setupSql }}</pre>
        </a-tab-pane>
        <a-tab-pane key="pg" title="PostgreSQL 逻辑复制 (10+)">
          <pre class="cdc-sql-box">{{ oracleGuide.pgSetupSql || oracleGuide.setupSql }}</pre>
        </a-tab-pane>
        <a-tab-pane key="oracle" title="Oracle LogMiner / ORA_ROWSCN">
          <pre class="cdc-sql-box">{{ oracleGuide.oracleSetupSql || oracleGuide.setupSql }}</pre>
        </a-tab-pane>
      </a-tabs>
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
  sourceType: 'MYSQL_BINLOG',
  sourceDsCode: 'ds_local_duckdb',
  sourceSchema: 'public',
  sourceTable: '',
  primaryKeyCol: 'id',
  targetTable: 'ods.ods_cdc_table',
  pollIntervalMs: 2000,
  lastOffset: '0',
  snapshotMode: 'INITIAL',
  snapshotBatchSize: 2000,
  serverId: 100861,
  slotName: '',
  publicationName: '',
  pluginName: 'pgoutput',
});

const hasRunning = computed(() => streams.value.some((s) => s.status === 'RUNNING'));

function sourceLabel(t: string) {
  if (t === 'MYSQL_BINLOG') return 'MySQL Binlog v4';
  if (t === 'PG_LOGICAL') return 'PG 逻辑复制';
  if (t === 'ORACLE_LOGMINER') return 'Oracle LogMiner';
  if (t === 'ORACLE_SCN') return 'Oracle ORA_ROWSCN';
  if (t === 'ORACLE_SIMULATOR') return 'Oracle LogMiner 演示';
  if (t === 'JDBC_POLLING') return 'JDBC 水位线轮询';
  return t;
}

function sourceColor(t: string) {
  if (t === 'MYSQL_BINLOG') return 'arcoblue';
  if (t === 'PG_LOGICAL') return 'purple';
  if (t?.startsWith('ORACLE')) return 'orangered';
  return 'gray';
}

function snapshotLabel(status: string, mode: string) {
  if (mode === 'INCREMENTAL_ONLY' || status === 'SKIPPED') return '仅增量';
  if (status === 'COMPLETED') return '快照完成 · 已衔接';
  if (status === 'RUNNING') return '快照执行中...';
  if (status === 'FAILED') return '快照失败';
  return '待执行快照';
}

function snapshotColor(status: string) {
  if (status === 'COMPLETED') return 'green';
  if (status === 'RUNNING') return 'arcoblue';
  if (status === 'FAILED') return 'red';
  return 'gray';
}

function opColor(op: string) {
  if (op === 'INSERT') return 'green';
  if (op === 'UPDATE') return 'arcoblue';
  if (op === 'DELETE') return 'red';
  if (op === 'SNAPSHOT') return 'purple';
  return 'gray';
}

async function loadStreams(silent = false) {
  if (!silent) loading.value = true;
  try {
    streams.value = (await dmpApi.listCdcStreams()).items || [];
    if (!activeEventStream.value && streams.value.length) {
      activeEventStream.value = streams.value[0];
      await loadEvents(streams.value[0].stream_code);
    }
  } catch (e: any) {
    if (!silent) Message.error(e.message);
  } finally {
    if (!silent) loading.value = false;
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
    form.snapshotMode = record.snapshot_mode || 'INITIAL';
    form.snapshotBatchSize = record.snapshot_batch_size || 2000;
    form.serverId = record.server_id || 100861;
    form.slotName = record.slot_name || '';
    form.publicationName = record.publication_name || '';
    form.pluginName = record.plugin_name || 'pgoutput';
  } else {
    isEdit.value = false;
    Object.assign(form, {
      streamCode: `cdc_log_${Date.now() % 1000}`,
      streamName: '',
      sourceType: 'MYSQL_BINLOG',
      sourceDsCode: 'ds_local_duckdb',
      sourceSchema: 'public',
      sourceTable: '',
      primaryKeyCol: 'id',
      targetTable: 'ods.ods_cdc_table',
      pollIntervalMs: 2000,
      lastOffset: '0',
      snapshotMode: 'INITIAL',
      snapshotBatchSize: 2000,
      serverId: 100861,
      slotName: '',
      publicationName: '',
      pluginName: 'pgoutput',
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

async function resetSnapshot(record: any) {
  try {
    await dmpApi.resetCdcSnapshot(record.stream_code);
    Message.success(`已重置 ${record.stream_code} 快照状态，下次拉取将重新执行全量快照并衔接增量日志`);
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
    Message.info(`已停止 CDC 通道 ${code}（日志位点已保存）`);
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
      loadStreams(true);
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
